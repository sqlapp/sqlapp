/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.purge;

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

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.partition.Db2PartitionApplySupport;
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
 * Row purge on IBM Db2 LUW 11.5 and later.
 * <p>
 * A batch is the searched delete
 * {@code DELETE FROM s.t WHERE <predicate> FETCH FIRST CAST(? AS INTEGER) ROWS ONLY}:
 * the predicate is on the deleted rows themselves, so no unique key is needed.
 * Db2 11.5 documents the fetch clause of a searched delete, with an expression
 * as its row count. Regular and range-partitioned tables are supported; views,
 * nicknames, materialized query tables, temporary tables and system-period
 * temporal tables (whose deleted rows move to the history table) are
 * {@code UNSUPPORTED}. {@code skipLocked} is not supported.
 * </p>
 * <p>
 * {@code lockTimeout} is {@code SET CURRENT LOCK TIMEOUT}, which also limits
 * row locks; {@code statementTimeout} is the JDBC query timeout. The run lock
 * is {@code DBMS_LOCK} on Db2 12 and later, and otherwise a lock in this JVM,
 * reported as {@code IN_JVM_RUN_LOCK}; see {@link Db2PartitionApplySupport}.
 * Privileges are not checked in advance: they can come from groups and roles
 * that the catalog does not resolve for the user, so a missing privilege fails
 * the first batch.
 * </p>
 * <p>
 * The metadata of every table is read with four {@code SYSCAT} queries for each
 * 300 tables.
 * </p>
 */
public class Db2RowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of Db2 LUW. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("db2-delete-fetch-first",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, true);

	/** Name of {@link #executionSettings}: {@code DBMS_LOCK} or {@code IN_JVM}. */
	static final String RUN_LOCK = "runLock";

	/** Tables of one catalog query. */
	static final int CHUNK = 300;

	/** Default auto batch size for row-organized tables. */
	static final int ROW_ORGANIZED_BATCH_SIZE = 1000;

	/** Default auto batch size for column-organized (BLU) tables. */
	static final int COLUMN_ORGANIZED_BATCH_SIZE = 10000;

	private static final int SQLCODE_DEADLOCK_OR_TIMEOUT = -911;
	private static final int SQLCODE_DEADLOCK_OR_TIMEOUT_NO_ROLLBACK = -913;
	private static final int SQLCODE_INTERRUPTED = -952;
	private static final int SQLCODE_COMMUNICATION = -4499;

	private final Dialect dialect;

	public Db2RowPurgeSupport(Dialect dialect) {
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
			query(connection, "SELECT TRIM(t.TABSCHEMA), TRIM(t.TABNAME), t.TYPE, t.TEMPORALTYPE, t.TBSPACEID, "
					+ "t.TABLEID, t.CREATE_TIME, CASE WHEN EXISTS (SELECT 1 FROM SYSCAT.DATAPARTITIONEXPRESSION e "
					+ "WHERE e.TABSCHEMA = t.TABSCHEMA AND e.TABNAME = t.TABNAME) THEN 1 ELSE 0 END, t.TABLEORG "
					+ "FROM SYSCAT.TABLES t WHERE " + names("t.TABSCHEMA", "t.TABNAME", chunk.size()), chunk,
					rs -> found.put(key(rs.getString(1), rs.getString(2)),
							new Object[] {
									trim(rs.getString(3)), trim(rs.getString(4)), identity(rs.getString(1),
											rs.getString(2), rs.getInt(5), rs.getInt(6), rs.getTimestamp(7)),
									rs.getInt(8) == 1, trim(rs.getString(9)) }));
			// regular and clustering B-tree indexes; block, dimension, XML and text
			// indexes are not range indexes on a column
			query(connection,
					"SELECT TRIM(TABSCHEMA), TRIM(TABNAME), TRIM(INDNAME) FROM SYSCAT.INDEXES "
							+ "WHERE INDEXTYPE IN ('REG', 'CLUS') AND " + names("TABSCHEMA", "TABNAME", chunk.size()),
					chunk, rs -> indexes.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashSet<>())
							.add(rs.getString(3)));
			query(connection,
					"SELECT TRIM(REFTABSCHEMA), TRIM(REFTABNAME), TRIM(CONSTNAME), TRIM(TABSCHEMA), "
							+ "TRIM(TABNAME), DELETERULE FROM SYSCAT.REFERENCES WHERE "
							+ names("REFTABSCHEMA", "REFTABNAME", chunk.size()),
					chunk, rs -> {
						ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(3));
						fk.setSchemaName(rs.getString(4));
						fk.setTableName(rs.getString(5));
						fk.setDeleteRule(deleteRule(rs.getString(6)));
						incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>()).add(fk);
					});
			// TRIGEVENT 'M' is a trigger of several events
			query(connection,
					"SELECT TRIM(TABSCHEMA), TRIM(TABNAME), TRIM(TRIGNAME) FROM SYSCAT.TRIGGERS "
							+ "WHERE (TRIGEVENT = 'D' OR TRIGEVENT = 'M' AND EVENTDELETE = 'Y') AND "
							+ names("TABSCHEMA", "TABNAME", chunk.size()),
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
			RowPurgeTableMetadata.Kind kind = kind((String) row[0], (String) row[1], (Boolean) row[3], issues);
			int recommendedBatchSize = kind == RowPurgeTableMetadata.Kind.UNSUPPORTED ? ROW_ORGANIZED_BATCH_SIZE
					: recommendedBatchSize((String) row[4], issues);
			Set<String> usable = indexes.getOrDefault(key, Set.of());
			Set<String> rangeIndexes = new HashSet<>();
			for (Index index : table.getIndexes()) {
				if (usable.contains(index.getName())) {
					rangeIndexes.add(index.getName());
				}
			}
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, kind,
					kind == RowPurgeTableMetadata.Kind.UNSUPPORTED ? null : STRATEGY, rangeIndexes,
					incoming.getOrDefault(key, List.of()), triggers.getOrDefault(key, List.of()), issues,
					recommendedBatchSize);
			result.add(
					new Inspection(metadata, new TableIdentity((Long) row[2], table.getSchemaName(), table.getName())));
		}
		return result;
	}

	/**
	 * @param type        {@code SYSCAT.TABLES.TYPE}
	 * @param temporal    {@code SYSCAT.TABLES.TEMPORALTYPE}
	 * @param partitioned whether the table has data partitions
	 * @param issues      diagnostics to add to
	 * @return the kind of the table
	 */
	public RowPurgeTableMetadata.Kind kind(String type, String temporal, boolean partitioned,
			List<RowPurgePlanIssue> issues) {
		String reason = null;
		if (!"T".equals(type)) {
			reason = "a table of type " + type + "; only regular tables (type T) are purged";
		} else if ("S".equals(temporal) || "B".equals(temporal)) {
			reason = "a system-period temporal table, whose deleted rows move to its history table";
		}
		if (reason != null) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
					"Row purge does not delete from " + reason));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		return partitioned ? RowPurgeTableMetadata.Kind.PARTITIONED : RowPurgeTableMetadata.Kind.REGULAR;
	}

	/**
	 * @param tableOrg {@code SYSCAT.TABLES.TABLEORG} ({@code R} row-organized,
	 *                 {@code C} column-organized)
	 * @param issues   diagnostics to add to
	 * @return the recommended batch size for automatic batch sizing
	 */
	public int recommendedBatchSize(String tableOrg, List<RowPurgePlanIssue> issues) {
		if ("C".equalsIgnoreCase(tableOrg)) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.WARNING,
					RowPurgePlanIssue.Code.COLUMN_STORE_TABLE,
					"Db2 column-organized table (TABLEORG = 'C'): deletes do not immediately reclaim space; consider "
							+ "REORG TABLE ... RECLAIM EXTENTS or detaching old partitions"));
			return COLUMN_ORGANIZED_BATCH_SIZE;
		}
		return ROW_ORGANIZED_BATCH_SIZE;
	}

	/** The identity of partition maintenance, so that plans of both agree. */
	private static long identity(String schema, String table, int tbspaceId, int tableId,
			java.sql.Timestamp createTime) {
		return tbspaceId > 0 && tableId > 0 ? Db2PartitionApplySupport.encodeTableId(tbspaceId, tableId)
				: Db2PartitionApplySupport.hashParentId(schema, table, createTime);
	}

	private static CascadeRule deleteRule(String code) {
		if (code == null) {
			return null;
		}
		return switch (code.trim().toUpperCase(Locale.ROOT)) {
		case "A" -> CascadeRule.None;
		case "R" -> CascadeRule.Restrict;
		case "C" -> CascadeRule.Cascade;
		case "N" -> CascadeRule.SetNull;
		default -> null;
		};
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT TRIM(TABSCHEMA), TRIM(TABNAME), "
				+ "TBSPACEID, TABLEID, CREATE_TIME FROM SYSCAT.TABLES WHERE TABSCHEMA = ? AND TABNAME = ? AND TYPE = 'T'")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(
						identity(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getTimestamp(5)),
						rs.getString(1), rs.getString(2)) : null;
			}
		}
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("DELETE FROM " + table(plan) + " WHERE " + predicate.sql()
				+ " FETCH FIRST CAST(? AS INTEGER) ROWS ONLY", parameters);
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
		return new RowPurgeStatement("SELECT COUNT(*) FROM (SELECT 1 FROM " + table(plan) + " WHERE " + predicate.sql()
				+ " FETCH FIRST CAST(? AS INTEGER) ROWS ONLY) s", parameters);
	}

	/**
	 * Whether the run lock is {@code DBMS_LOCK} or a lock in this JVM.
	 */
	@Override
	public Map<String, String> executionSettings(Connection connection, RowPurgePlan plan) throws SQLException {
		return Map.of(RUN_LOCK, Db2PartitionApplySupport.isDbmsLockAvailable(connection) ? "DBMS_LOCK" : "IN_JVM");
	}

	@Override
	public List<RowPurgePlanIssue> executionIssues(Map<String, String> settings, RowPurgePlan plan) {
		if ("IN_JVM".equals(settings.get(RUN_LOCK))) {
			return List.of(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.WARNING,
					RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK, "DBMS_LOCK is not used (Db2 before 12, or no "
							+ "DBMS_LOCK module): the run lock keeps apart only runs of this JVM"));
		}
		return List.of();
	}

	/**
	 * SQLCODE -911 and -913 are a deadlock (reason code 2) or a lock timeout
	 * (reason code 68); both have SQLSTATE 40001 or 57033, so the reason code
	 * decides.
	 */
	@Override
	public FailureKind classify(SQLException e) {
		for (Throwable current = e; current != null; current = current.getCause()) {
			if (current instanceof SQLTimeoutException) {
				return FailureKind.STATEMENT_TIMEOUT;
			}
			if (current instanceof SQLException sql) {
				int code = sql.getErrorCode();
				String state = sql.getSQLState();
				if (code == SQLCODE_DEADLOCK_OR_TIMEOUT || code == SQLCODE_DEADLOCK_OR_TIMEOUT_NO_ROLLBACK) {
					String reason = reasonCode(sql.getMessage());
					if ("68".equals(reason)) {
						return FailureKind.LOCK_TIMEOUT;
					}
					if ("2".equals(reason)) {
						return FailureKind.DEADLOCK;
					}
				}
				if (code == SQLCODE_INTERRUPTED || "57014".equals(state)) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (code == SQLCODE_COMMUNICATION || state != null && state.startsWith("08")) {
					return FailureKind.CONNECTION;
				}
				if (state != null && state.startsWith("23")) {
					return FailureKind.CONSTRAINT;
				}
			}
		}
		return FailureKind.OTHER;
	}

	/**
	 * @return the reason code of a JCC message, such as {@code 68} of
	 *         {@code SQLERRMC=68} or {@code reason code "68"}, or {@code null}
	 */
	static String reasonCode(String message) {
		if (message == null) {
			return null;
		}
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)(?:SQLERRMC=|reason code[ =]\"?)(\\d+)")
				.matcher(message);
		return m.find() ? m.group(1) : null;
	}

	private String table(RowPurgePlan plan) {
		return dialect.quoteIdentifier(plan.target().schemaName()) + "."
				+ dialect.quoteIdentifier(plan.target().tableName());
	}

	private static String trim(String value) {
		return value == null ? null : value.trim();
	}

	private static String key(String schema, String table) {
		return trim(schema) + "\n" + trim(table);
	}

	/**
	 * {@code (schema = ? AND table = ?) OR ...} in parentheses: Db2 rejects a list
	 * of row values after {@code IN} (SQLCODE -104).
	 */
	static String names(String schema, String table, int count) {
		StringBuilder builder = new StringBuilder("(");
		for (int i = 0; i < count; i++) {
			builder.append(i == 0 ? "" : " OR ").append('(').append(schema).append(" = ? AND ").append(table)
					.append(" = ?)");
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
