/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Row purge on SAP HANA 2.0 and later.
 * <p>
 * The {@code DELETE} of SAP HANA has no row limit, so a batch selects at most
 * {@code batchSize} keys and deletes those rows, checking the predicate again
 * on them:
 * {@code DELETE FROM s.t WHERE k IN (SELECT k FROM s.t WHERE <predicate> LIMIT ?) AND <predicate>}.
 * The table needs a primary key or a unique key of not null columns; the
 * primary and unique keys of SAP HANA are always enforced and not deferrable.
 * Row and column tables, regular or partitioned, are supported; temporary,
 * insert-only, replica, virtual and temporal tables are {@code UNSUPPORTED}.
 * {@code skipLocked} is not supported.
 * </p>
 * <p>
 * SAP HANA has no named server lock: the run lock is kept in this JVM, which
 * the plan reports as {@code IN_JVM_RUN_LOCK}. {@code lockTimeout} is
 * {@code SET TRANSACTION LOCK WAIT TIMEOUT}, set for each batch;
 * {@code statementTimeout} is the JDBC query timeout. Privileges are not
 * checked in advance.
 * </p>
 * <p>
 * The metadata of every table is read with four catalog queries for each 300
 * tables.
 * </p>
 */
public class SapHanaRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of SAP HANA. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("saphana-key-limit",
			RowPurgeBatchStrategy.Identity.UNIQUE_KEY, false, true);

	/** Tables of one catalog query. */
	static final int CHUNK = 300;

	/** Default auto batch size for ROW tables. */
	static final int ROW_TABLE_BATCH_SIZE = 1000;

	/** Default auto batch size for COLUMN tables. */
	static final int COLUMN_TABLE_BATCH_SIZE = 10000;

	private static final int HANA_UNIQUE_VIOLATED = 301;
	private static final int HANA_FOREIGN_KEY_VIOLATED = 461;
	/** A delete or update that a foreign key restricts, as a batch meets it. */
	private static final int HANA_FOREIGN_KEY_RESTRICTED = 462;
	private static final int HANA_LOCK_WAIT_TIMEOUT = 131;
	private static final int HANA_DEADLOCK = 133;
	private static final int HANA_REQUEST_CANCELLED = 139;
	private static final int HANA_RESOURCE_BUSY_NOWAIT = 146;
	private static final int HANA_STATEMENT_TIMEOUT = 613;
	private static final int HANA_CLIENT_CONNECTION_FAILED = -10709;
	private static final int HANA_CLIENT_RECV_FAILED = -10807;
	private static final int HANA_CLIENT_SESSION_NOT_CONNECTED = -10821;

	/** Index types that serve a range of values. */
	static final Set<String> RANGE_INDEX_TYPES = Set.of("BTREE", "CPBTREE", "INVERTED VALUE", "INVERTED INDIVIDUAL");

	private final Dialect dialect;

	public SapHanaRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		Map<String, Object[]> found = new HashMap<>();
		Map<String, Set<String>> indexes = new HashMap<>();
		Map<String, Map<String, ForeignKeyConstraint>> incoming = new HashMap<>();
		Map<String, List<String>> triggers = new HashMap<>();
		for (int from = 0; from < tables.size(); from += CHUNK) {
			List<Table> chunk = tables.subList(from, Math.min(tables.size(), from + CHUNK));
			String in = in(chunk.size());
			query(connection, "SELECT t.SCHEMA_NAME, t.TABLE_NAME, t.TABLE_OID, t.TABLE_TYPE, t.IS_TEMPORARY, "
					+ "t.TEMPORAL_TYPE, t.IS_INSERT_ONLY, CASE WHEN t.IS_REPLICA = 'TRUE' THEN 'TRUE' ELSE 'FALSE' END, "
					+ "CASE WHEN EXISTS (SELECT 1 FROM PARTITIONED_TABLES p WHERE p.SCHEMA_NAME = t.SCHEMA_NAME "
					+ "AND p.TABLE_NAME = t.TABLE_NAME) THEN 1 ELSE 0 END FROM TABLES t "
					+ "WHERE (t.SCHEMA_NAME, t.TABLE_NAME) IN " + in, chunk,
					rs -> found.put(key(rs.getString(1), rs.getString(2)),
							new Object[] { rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6),
									rs.getString(7), rs.getString(8), rs.getInt(9) == 1 }));
			query(connection, "SELECT SCHEMA_NAME, TABLE_NAME, INDEX_NAME, INDEX_TYPE FROM INDEXES "
					+ "WHERE (SCHEMA_NAME, TABLE_NAME) IN " + in, chunk, rs -> {
						String type = rs.getString(4);
						if (type != null && RANGE_INDEX_TYPES.contains(type.toUpperCase(Locale.ROOT))) {
							indexes.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashSet<>())
									.add(rs.getString(3));
						}
					});
			query(connection,
					"SELECT DISTINCT REFERENCED_SCHEMA_NAME, REFERENCED_TABLE_NAME, CONSTRAINT_NAME, "
							+ "SCHEMA_NAME, TABLE_NAME, DELETE_RULE FROM REFERENTIAL_CONSTRAINTS "
							+ "WHERE (REFERENCED_SCHEMA_NAME, REFERENCED_TABLE_NAME) IN " + in,
					chunk, rs -> {
						ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(3));
						fk.setSchemaName(rs.getString(4));
						fk.setTableName(rs.getString(5));
						fk.setDeleteRule(deleteRule(rs.getString(6)));
						incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashMap<>())
								.put(rs.getString(4) + "\n" + rs.getString(5) + "\n" + rs.getString(3), fk);
					});
			query(connection, "SELECT SUBJECT_TABLE_SCHEMA, SUBJECT_TABLE_NAME, TRIGGER_NAME FROM TRIGGERS "
					+ "WHERE UPPER(TRIGGER_EVENT) LIKE '%DELETE%' AND (SUBJECT_TABLE_SCHEMA, SUBJECT_TABLE_NAME) IN "
					+ in, chunk,
					rs -> triggers.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>())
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
			RowPurgeTableMetadata.Kind kind = kind((String) row[1], (String) row[2], (String) row[3], (String) row[4],
					(String) row[5], (Boolean) row[6], issues);
			int recommendedBatchSize = kind == RowPurgeTableMetadata.Kind.UNSUPPORTED ? ROW_TABLE_BATCH_SIZE
					: recommendedBatchSize((String) row[1], issues);
			// primary and unique keys of SAP HANA are always enforced and never deferred
			for (UniqueConstraint constraint : table.getConstraints().getUniqueConstraints()) {
				constraint.setEnforced(Boolean.TRUE).setValidated(Boolean.TRUE);
				constraint.setDeferrability(Deferrability.NotDeferrable);
			}
			Set<String> usable = indexes.getOrDefault(key, Set.of());
			Set<String> rangeIndexes = new HashSet<>();
			for (Index index : table.getIndexes()) {
				if (usable.contains(index.getName())) {
					rangeIndexes.add(index.getName());
				}
			}
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, kind,
					kind == RowPurgeTableMetadata.Kind.UNSUPPORTED ? null : STRATEGY, rangeIndexes,
					List.copyOf(incoming.getOrDefault(key, Map.of()).values()), triggers.getOrDefault(key, List.of()),
					issues, recommendedBatchSize);
			// the id is TABLE_OID, as in partition maintenance, whose run lock it names
			result.add(
					new Inspection(metadata, new TableIdentity((Long) row[0], table.getSchemaName(), table.getName())));
		}
		return result;
	}

	/**
	 * @return the kind of the table, from the columns of {@code SYS.TABLES}
	 */
	public RowPurgeTableMetadata.Kind kind(String tableType, String temporary, String temporalType, String insertOnly,
			String replica, boolean partitioned, List<RowPurgePlanIssue> issues) {
		String reason = null;
		if (tableType == null || !Set.of("ROW", "COLUMN").contains(tableType.toUpperCase(Locale.ROOT))) {
			reason = "a table of type " + tableType + "; only row and column tables are purged";
		} else if ("TRUE".equalsIgnoreCase(temporary)) {
			reason = "a temporary table";
		} else if (temporalType != null) {
			reason = "a temporal table (" + temporalType + "), whose deleted rows are kept as history";
		} else if ("TRUE".equalsIgnoreCase(insertOnly)) {
			reason = "an insert-only table";
		} else if ("TRUE".equalsIgnoreCase(replica)) {
			reason = "a replica table";
		}
		if (reason != null) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
					"Row purge does not delete from " + reason));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		return partitioned ? RowPurgeTableMetadata.Kind.PARTITIONED : RowPurgeTableMetadata.Kind.REGULAR;
	}

	/**
	 * @param tableType {@code SYS.TABLES.TABLE_TYPE} ({@code ROW} or {@code COLUMN})
	 * @param issues    diagnostics to add to
	 * @return the recommended batch size for automatic batch sizing
	 */
	public int recommendedBatchSize(String tableType, List<RowPurgePlanIssue> issues) {
		if ("COLUMN".equalsIgnoreCase(tableType)) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.WARNING,
					RowPurgePlanIssue.Code.COLUMN_STORE_TABLE,
					"SAP HANA COLUMN table: deletes accumulate in delta/MVCC storage until merged; consider "
							+ "MERGE DELTA after large purges or dropping old partitions"));
			return COLUMN_TABLE_BATCH_SIZE;
		}
		return ROW_TABLE_BATCH_SIZE;
	}

	private static CascadeRule deleteRule(String rule) {
		if (rule == null) {
			return null;
		}
		return switch (rule.toUpperCase(Locale.ROOT)) {
		case "RESTRICT", "NO ACTION" -> CascadeRule.Restrict;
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
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT TABLE_OID FROM TABLES WHERE SCHEMA_NAME = ? AND TABLE_NAME = ?")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(rs.getLong(1), schemaName, tableName) : null;
			}
		}
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		List<String> keys = plan.target().rowIdentityColumns();
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(predicate.parameters());
		String columns = String.join(", ", keys.stream().map(dialect::quoteIdentifier).toList());
		String target = keys.size() == 1 ? columns : "(" + columns + ")";
		return new RowPurgeStatement("DELETE FROM " + table(plan) + " WHERE " + target + " IN (SELECT " + columns
				+ " FROM " + table(plan) + " WHERE " + predicate.sql() + " LIMIT ?) AND " + predicate.sql(),
				parameters);
	}

	@Override
	public RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		if (mode == CountMode.EXACT) {
			return new RowPurgeStatement("SELECT COUNT(*) FROM " + table(plan) + " WHERE " + predicate.sql(),
					predicate.parameters());
		}
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement(
				"SELECT COUNT(*) FROM (SELECT 1 FROM " + table(plan) + " WHERE " + predicate.sql() + " LIMIT ?) s",
				parameters);
	}

	/** The run lock is always in the JVM. */
	@Override
	public List<RowPurgePlanIssue> executionIssues(Map<String, String> settings, RowPurgePlan plan) {
		return List.of(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.WARNING, RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK,
				"SAP HANA has no named server lock: the run lock keeps apart only runs of this JVM"));
	}

	@Override
	public FailureKind classify(SQLException e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof SQLTransientConnectionException || t instanceof SQLNonTransientConnectionException) {
				return FailureKind.CONNECTION;
			}
			if (t instanceof SQLTimeoutException) {
				return FailureKind.STATEMENT_TIMEOUT;
			}
			if (t instanceof SQLException sql) {
				int code = sql.getErrorCode();
				if (code == HANA_DEADLOCK) {
					return FailureKind.DEADLOCK;
				}
				if (code == HANA_LOCK_WAIT_TIMEOUT || code == HANA_RESOURCE_BUSY_NOWAIT) {
					return FailureKind.LOCK_TIMEOUT;
				}
				if (code == HANA_REQUEST_CANCELLED || code == HANA_STATEMENT_TIMEOUT) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (code == HANA_FOREIGN_KEY_VIOLATED || code == HANA_FOREIGN_KEY_RESTRICTED
						|| code == HANA_UNIQUE_VIOLATED) {
					return FailureKind.CONSTRAINT;
				}
				if (code == HANA_CLIENT_CONNECTION_FAILED || code == HANA_CLIENT_RECV_FAILED
						|| code == HANA_CLIENT_SESSION_NOT_CONNECTED) {
					return FailureKind.CONNECTION;
				}
			}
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
