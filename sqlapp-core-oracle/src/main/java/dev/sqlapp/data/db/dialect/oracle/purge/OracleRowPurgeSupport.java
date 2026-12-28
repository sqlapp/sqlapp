/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oracle.partition.OraclePartitionApplySupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge on Oracle Database 12.2 (18c dialect) and later.
 * <p>
 * A batch is {@code DELETE FROM s.t WHERE <predicate> AND ROWNUM <= ?}: the
 * predicate is on the deleted rows themselves, so no unique key is needed. When
 * a row changes under a waiting {@code DELETE}, Oracle restarts the statement
 * with the current values (write consistency), so a row that no longer matches
 * is not deleted. Regular and partitioned heap and index-organized tables are
 * supported; temporary, nested, external tables and the container tables of
 * materialized views are {@code UNSUPPORTED}. {@code skipLocked} is not
 * supported.
 * </p>
 * <p>
 * The cutoff of a {@code DATE} column ({@link DataType#DATETIME}) is bound as
 * {@code CAST(? AS DATE)}, so that the column is not converted to
 * {@code TIMESTAMP} and its index stays usable.
 * </p>
 * <p>
 * Oracle has no lock timeout for DML: a batch waiting for a row lock is limited
 * by the statement timeout only (the JDBC query timeout). The run lock is
 * {@code DBMS_LOCK} when the user can execute it, otherwise a lock in this JVM,
 * reported as {@code IN_JVM_RUN_LOCK}; see {@link OraclePartitionApplySupport}.
 * </p>
 * <p>
 * The metadata of every table is read with four dictionary queries for each 300
 * tables. The {@code ALL_} views show only what the user can see: a foreign key
 * or a trigger in a schema the user cannot access is not seen, so the plan
 * cannot report it.
 * </p>
 */
public class OracleRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of Oracle. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("oracle-delete-rownum",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, true);

	/** Name of {@link #executionSettings}: {@code DBMS_LOCK} or {@code IN_JVM}. */
	static final String RUN_LOCK = "runLock";

	/** Tables of one dictionary query; Oracle allows 1000 expressions in a list. */
	static final int CHUNK = 300;

	private static final int ORA_RESOURCE_BUSY = 54;
	private static final int ORA_DEADLOCK = 60;
	private static final int ORA_USER_CANCEL = 1013;
	private static final int ORA_CHILD_RECORD_FOUND = 2292;
	private static final int ORA_EOF_ON_COMM = 3113;
	private static final int ORA_NOT_CONNECTED = 3114;
	private static final int ORA_TIMEOUT_WAITING_LOCK = 4021;
	private static final int ORA_RESOURCE_BUSY_WAIT = 30006;
	private static final int ORA_IO_ERROR = 17002;
	private static final int ORA_CLOSED_CONNECTION = 17008;

	private final Dialect dialect;

	public OracleRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		Map<String, Object[]> found = new HashMap<>();
		Map<String, Set<String>> indexes = new HashMap<>();
		Map<String, List<ForeignKeyConstraint>> incoming = new HashMap<>();
		Map<String, List<String>> triggers = new HashMap<>();
		for (int from = 0; from < tables.size(); from += CHUNK) {
			List<Table> chunk = tables.subList(from, Math.min(tables.size(), from + CHUNK));
			String in = in(chunk.size());
			query(connection, "SELECT t.OWNER, t.TABLE_NAME, t.PARTITIONED, t.TEMPORARY, t.NESTED, t.DROPPED, "
					+ "o.OBJECT_ID, (SELECT COUNT(*) FROM ALL_EXTERNAL_TABLES e WHERE e.OWNER = t.OWNER "
					+ "AND e.TABLE_NAME = t.TABLE_NAME), (SELECT COUNT(*) FROM ALL_MVIEWS m WHERE m.OWNER = t.OWNER "
					+ "AND m.CONTAINER_NAME = t.TABLE_NAME) FROM ALL_TABLES t JOIN ALL_OBJECTS o ON o.OWNER = t.OWNER "
					+ "AND o.OBJECT_NAME = t.TABLE_NAME AND o.OBJECT_TYPE = 'TABLE' AND o.SUBOBJECT_NAME IS NULL "
					+ "WHERE (t.OWNER, t.TABLE_NAME) IN " + in, chunk,
					rs -> found.put(key(rs.getString(1), rs.getString(2)),
							new Object[] { rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
									rs.getLong(7), rs.getLong(8), rs.getLong(9) }));
			// B-tree indexes that the optimizer may use for a range: not bitmap, reverse
			// key, function-based, invisible or unusable
			query(connection, "SELECT i.TABLE_OWNER, i.TABLE_NAME, i.INDEX_NAME FROM ALL_INDEXES i "
					+ "WHERE (i.TABLE_OWNER, i.TABLE_NAME) IN " + in
					+ " AND i.INDEX_TYPE IN ('NORMAL', 'IOT - TOP') AND i.STATUS IN ('VALID', 'N/A') "
					+ "AND i.VISIBILITY = 'VISIBLE' AND i.FUNCIDX_STATUS IS NULL AND NOT EXISTS (SELECT 1 "
					+ "FROM ALL_IND_PARTITIONS p WHERE p.INDEX_OWNER = i.OWNER AND p.INDEX_NAME = i.INDEX_NAME "
					+ "AND p.STATUS = 'UNUSABLE') AND NOT EXISTS (SELECT 1 FROM ALL_IND_SUBPARTITIONS s "
					+ "WHERE s.INDEX_OWNER = i.OWNER AND s.INDEX_NAME = i.INDEX_NAME AND s.STATUS = 'UNUSABLE')", chunk,
					rs -> indexes.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashSet<>())
							.add(rs.getString(3)));
			query(connection,
					"SELECT p.OWNER, p.TABLE_NAME, c.CONSTRAINT_NAME, c.OWNER, c.TABLE_NAME, c.DELETE_RULE "
							+ "FROM ALL_CONSTRAINTS c JOIN ALL_CONSTRAINTS p ON p.OWNER = c.R_OWNER "
							+ "AND p.CONSTRAINT_NAME = c.R_CONSTRAINT_NAME WHERE c.CONSTRAINT_TYPE = 'R' "
							+ "AND (p.OWNER, p.TABLE_NAME) IN " + in,
					chunk, rs -> {
						ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(3));
						fk.setSchemaName(rs.getString(4));
						fk.setTableName(rs.getString(5));
						fk.setDeleteRule(deleteRule(rs.getString(6)));
						incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>()).add(fk);
					});
			query(connection,
					"SELECT TABLE_OWNER, TABLE_NAME, TRIGGER_NAME FROM ALL_TRIGGERS "
							+ "WHERE TRIM(BASE_OBJECT_TYPE) = 'TABLE' AND TRIGGERING_EVENT LIKE '%DELETE%' "
							+ "AND (TABLE_OWNER, TABLE_NAME) IN " + in,
					chunk, rs -> triggers.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>())
							.add(rs.getString(3)));
		}
		List<Inspection> result = new ArrayList<>();
		for (Table table : tables) {
			String key = key(table.getSchemaName(), table.getName());
			Object[] row = found.get(key);
			if (row == null) {
				continue;
			}
			List<RowPurgePlanIssue> issues = new ArrayList<>();
			RowPurgeTableMetadata.Kind kind = kind(row, issues);
			Set<String> usable = indexes.getOrDefault(key, Set.of());
			Set<String> rangeIndexes = new HashSet<>();
			for (Index index : table.getIndexes()) {
				if (usable.contains(index.getName())) {
					rangeIndexes.add(index.getName());
				}
			}
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, kind,
					kind == RowPurgeTableMetadata.Kind.UNSUPPORTED ? null : STRATEGY, rangeIndexes,
					incoming.getOrDefault(key, List.of()), triggers.getOrDefault(key, List.of()), issues);
			result.add(
					new Inspection(metadata, new TableIdentity((Long) row[4], table.getSchemaName(), table.getName())));
		}
		return result;
	}

	private static RowPurgeTableMetadata.Kind kind(Object[] row, List<RowPurgePlanIssue> issues) {
		String reason = null;
		if ("Y".equals(row[1])) {
			reason = "a temporary table";
		} else if ("YES".equals(row[2])) {
			reason = "a nested table";
		} else if ("YES".equals(row[3])) {
			reason = "a dropped table in the recycle bin";
		} else if ((Long) row[5] > 0) {
			reason = "an external table";
		} else if ((Long) row[6] > 0) {
			reason = "the container table of a materialized view";
		}
		if (reason != null) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
					"Row purge does not delete from " + reason));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		return "YES".equals(row[0]) ? RowPurgeTableMetadata.Kind.PARTITIONED : RowPurgeTableMetadata.Kind.REGULAR;
	}

	private static CascadeRule deleteRule(String rule) {
		if (rule == null) {
			return null;
		}
		return switch (rule.toUpperCase(Locale.ROOT)) {
		case "NO ACTION" -> CascadeRule.None;
		case "CASCADE" -> CascadeRule.Cascade;
		case "SET NULL" -> CascadeRule.SetNull;
		default -> null;
		};
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT o.OBJECT_ID FROM ALL_OBJECTS o "
				+ "JOIN ALL_TABLES t ON t.OWNER = o.OWNER AND t.TABLE_NAME = o.OBJECT_NAME "
				+ "WHERE o.OWNER = ? AND o.OBJECT_NAME = ? AND o.OBJECT_TYPE = 'TABLE' AND o.SUBOBJECT_NAME IS NULL")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(rs.getLong(1), schemaName, tableName) : null;
			}
		}
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = predicate(plan);
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("DELETE FROM " + table(plan) + " WHERE " + predicate.sql() + " AND ROWNUM <= ?",
				parameters);
	}

	@Override
	public RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode) {
		RowPurgeStatement predicate = predicate(plan);
		if (mode == CountMode.EXACT) {
			return new RowPurgeStatement("SELECT COUNT(*) FROM " + table(plan) + " WHERE " + predicate.sql(),
					predicate.parameters());
		}
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("SELECT COUNT(*) FROM (SELECT 1 FROM " + table(plan) + " WHERE " + predicate.sql()
				+ " AND ROWNUM <= ?)", parameters);
	}

	/**
	 * The shared predicate, with the cutoff of a {@code DATE} column cast to
	 * {@code DATE}.
	 */
	RowPurgeStatement predicate(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		String expiry = dialect.quoteIdentifier(plan.target().expiryColumn()) + " < ?";
		if (plan.target().expiryType() != DataType.DATETIME || !predicate.sql().startsWith(expiry)) {
			return predicate;
		}
		return new RowPurgeStatement(dialect.quoteIdentifier(plan.target().expiryColumn()) + " < CAST(? AS DATE)"
				+ predicate.sql().substring(expiry.length()), predicate.parameters());
	}

	/**
	 * Whether the run lock is {@code DBMS_LOCK} or a lock in this JVM.
	 */
	@Override
	public Map<String, String> executionSettings(Connection connection, RowPurgePlan plan) throws SQLException {
		return Map.of(RUN_LOCK, OraclePartitionApplySupport.isDbmsLockAvailable(connection) ? "DBMS_LOCK" : "IN_JVM");
	}

	@Override
	public List<RowPurgePlanIssue> executionIssues(Map<String, String> settings, RowPurgePlan plan) {
		if ("IN_JVM".equals(settings.get(RUN_LOCK))) {
			return List.of(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.WARNING,
					RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK, "The user cannot execute DBMS_LOCK: the run lock keeps "
							+ "apart only runs of this JVM; runs of other processes are not excluded"));
		}
		return List.of();
	}

	/**
	 * Needs {@code DELETE} and {@code SELECT} (or {@code READ}) on the table: as
	 * its owner, granted to the user, to {@code PUBLIC} or to an enabled role, or
	 * through {@code DELETE ANY TABLE} and {@code SELECT ANY TABLE}.
	 */
	@Override
	public String permissionProblem(Connection connection, TableIdentity table) throws SQLException {
		String grantee = " AND (p.GRANTEE IN (USER, 'PUBLIC') OR p.GRANTEE IN (SELECT ROLE FROM SESSION_ROLES))";
		try (PreparedStatement statement = connection.prepareStatement("SELECT "
				+ "(SELECT COUNT(*) FROM DUAL WHERE ? = USER), "
				+ "(SELECT COUNT(*) FROM ALL_TAB_PRIVS p WHERE p.TABLE_SCHEMA = ? AND p.TABLE_NAME = ? "
				+ "AND p.PRIVILEGE = 'DELETE'" + grantee + "), "
				+ "(SELECT COUNT(*) FROM ALL_TAB_PRIVS p WHERE p.TABLE_SCHEMA = ? AND p.TABLE_NAME = ? "
				+ "AND p.PRIVILEGE IN ('SELECT', 'READ')" + grantee + "), "
				+ "(SELECT COUNT(*) FROM SESSION_PRIVS WHERE PRIVILEGE = 'DELETE ANY TABLE'), "
				+ "(SELECT COUNT(*) FROM SESSION_PRIVS WHERE PRIVILEGE IN ('SELECT ANY TABLE', 'READ ANY TABLE')) "
				+ "FROM DUAL")) {
			statement.setString(1, table.schemaName());
			statement.setString(2, table.schemaName());
			statement.setString(3, table.tableName());
			statement.setString(4, table.schemaName());
			statement.setString(5, table.tableName());
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
				if (rs.getLong(1) > 0) {
					return null;
				}
				List<String> missing = new ArrayList<>();
				if (rs.getLong(2) == 0 && rs.getLong(4) == 0) {
					missing.add("DELETE");
				}
				if (rs.getLong(3) == 0 && rs.getLong(5) == 0) {
					missing.add("SELECT");
				}
				return missing.isEmpty() ? null
						: "The user lacks " + String.join(", ", missing) + " on " + table.schemaName() + "."
								+ table.tableName();
			}
		}
	}

	@Override
	public FailureKind classify(SQLException e) {
		int code = e.getErrorCode();
		if (code == ORA_DEADLOCK) {
			return FailureKind.DEADLOCK;
		}
		if (code == ORA_RESOURCE_BUSY || code == ORA_RESOURCE_BUSY_WAIT || code == ORA_TIMEOUT_WAITING_LOCK) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (code == ORA_USER_CANCEL || e instanceof SQLTimeoutException) {
			// the JDBC query timeout cancels the statement
			return FailureKind.STATEMENT_TIMEOUT;
		}
		if (code == ORA_CHILD_RECORD_FOUND) {
			return FailureKind.CONSTRAINT;
		}
		if (code == ORA_EOF_ON_COMM || code == ORA_NOT_CONNECTED || code == ORA_IO_ERROR
				|| code == ORA_CLOSED_CONNECTION) {
			return FailureKind.CONNECTION;
		}
		return RowPurgeSupport.super.classify(e);
	}

	private String table(RowPurgePlan plan) {
		return dialect.quoteIdentifier(plan.target().schemaName()) + "."
				+ dialect.quoteIdentifier(plan.target().tableName());
	}

	private static String key(String schema, String table) {
		return schema + "\n" + table;
	}

	private static String in(int count) {
		StringBuilder builder = new StringBuilder("(");
		for (int i = 0; i < count; i++) {
			builder.append(i == 0 ? "(?, ?)" : ", (?, ?)");
		}
		return builder.append(')').toString();
	}

	@FunctionalInterface
	private interface RowHandler {
		void row(ResultSet rs) throws SQLException;
	}

	private static void query(Connection connection, String sql, List<Table> tables, RowHandler handler)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			int index = 1;
			for (Table table : tables) {
				statement.setString(index++, table.getSchemaName());
				statement.setString(index++, table.getName());
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					handler.row(rs);
				}
			}
		}
	}
}
