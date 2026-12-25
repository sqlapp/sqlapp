/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.purge.CountMode;
import dev.sqlapp.data.db.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.purge.RowPurgePlan;
import dev.sqlapp.data.db.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.purge.RowPurgeStatement;
import dev.sqlapp.data.db.purge.RowPurgeSupport;
import dev.sqlapp.data.db.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge on SQL Server 2016 SP1 and later.
 * <p>
 * A batch is {@code DELETE TOP (?) FROM s.t WHERE <predicate>}: the predicate
 * is on the deleted rows themselves, so no unique key is needed. SQL Server
 * reads the target of a data modification with locks on the current committed
 * rows, also under {@code READ_COMMITTED_SNAPSHOT}, so a row that no longer
 * matches is not deleted. Regular and partitioned disk-based tables are
 * supported; system-versioned temporal tables and their history tables,
 * memory-optimized, external and FileTable tables are {@code UNSUPPORTED}.
 * </p>
 * <p>
 * {@code skipLocked: true} adds {@code WITH (READPAST, READCOMMITTEDLOCK)}:
 * {@code READPAST} needs locking read committed, which
 * {@code READCOMMITTEDLOCK} gives also when the database reads committed data
 * from row versions. {@code READPAST} skips locked rows, not locked pages, and
 * is allowed only under {@code READ COMMITTED} and {@code REPEATABLE READ}: the
 * plan fails with {@code UNSAFE_EXECUTION_SETTING} for another isolation level
 * of the session. The isolation level is read on the planning connection and
 * again on the connection of the apply.
 * </p>
 * <p>
 * The cutoff of a {@code datetime} or {@code smalldatetime} column is cast to
 * the type of the column, so that the column is not converted to
 * {@code datetime2}. {@code batchSize} limits deleted rows, not locks: a large
 * batch can escalate to a table lock (about 5,000 locks).
 * </p>
 * <p>
 * The run lock is the session application lock of
 * {@link dev.sqlapp.data.db.dialect.sqlserver.maintenance.SqlServerMaintenanceSessionSupport}.
 * The metadata of every table is read with four catalog queries for each 300
 * tables.
 * </p>
 */
public class SqlServerRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of SQL Server. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("sqlserver-delete-top",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, true, true);

	/** Names of {@link #executionSettings}. */
	static final String ISOLATION = "transactionIsolationLevel";
	static final String READ_COMMITTED_SNAPSHOT = "readCommittedSnapshot";
	/** Set instead of the settings when they cannot be read. */
	static final String READ_ERROR = "readError";

	/** Tables of one catalog query; SQL Server allows 2,100 parameters. */
	static final int CHUNK = 300;

	private static final int ERROR_DEADLOCK = 1205;
	private static final int ERROR_LOCK_TIMEOUT = 1222;
	private static final int ERROR_REFERENCE = 547;

	private final Dialect dialect;

	public SqlServerRowPurgeSupport(Dialect dialect) {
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
			String names = names(chunk.size());
			String target = "FROM sys.tables t JOIN sys.schemas s ON s.schema_id = t.schema_id JOIN " + names
					+ " ON w.s = s.name AND w.t = t.name ";
			query(connection, "SELECT s.name, t.name, t.object_id, t.temporal_type, t.is_memory_optimized, "
					+ "t.is_external, t.is_filetable, CASE WHEN EXISTS (SELECT 1 FROM sys.indexes i "
					+ "JOIN sys.partition_schemes ps ON ps.data_space_id = i.data_space_id "
					+ "WHERE i.object_id = t.object_id AND i.index_id IN (0, 1)) THEN 1 ELSE 0 END " + target, chunk,
					rs -> found.put(key(rs.getString(1), rs.getString(2)),
							new Object[] { rs.getLong(3), rs.getInt(4), rs.getBoolean(5), rs.getBoolean(6),
									rs.getBoolean(7), rs.getInt(8) == 1 }));
			// enabled, unfiltered rowstore B-tree indexes
			query(connection, "SELECT s.name, t.name, i.name " + target + "JOIN sys.indexes i ON i.object_id = t.object_id "
					+ "WHERE i.type IN (1, 2) AND i.is_disabled = 0 AND i.is_hypothetical = 0 AND i.has_filter = 0",
					chunk, rs -> indexes.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new HashSet<>())
							.add(rs.getString(3)));
			// enabled foreign keys only: a disabled one is neither checked nor cascaded
			query(connection, "SELECT s.name, t.name, fk.name, cs.name, c.name, fk.delete_referential_action_desc "
					+ target + "JOIN sys.foreign_keys fk ON fk.referenced_object_id = t.object_id "
					+ "JOIN sys.tables c ON c.object_id = fk.parent_object_id "
					+ "JOIN sys.schemas cs ON cs.schema_id = c.schema_id WHERE fk.is_disabled = 0", chunk, rs -> {
						ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(3));
						fk.setSchemaName(rs.getString(4));
						fk.setTableName(rs.getString(5));
						fk.setDeleteRule(deleteRule(rs.getString(6)));
						incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>())
								.add(fk);
					});
			query(connection, "SELECT s.name, t.name, tr.name " + target
					+ "JOIN sys.triggers tr ON tr.parent_id = t.object_id JOIN sys.trigger_events te "
					+ "ON te.object_id = tr.object_id WHERE te.type_desc = 'DELETE' AND tr.is_disabled = 0", chunk,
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
			RowPurgeTableMetadata.Kind kind = kind((Integer) row[1], (Boolean) row[2], (Boolean) row[3],
					(Boolean) row[4], (Boolean) row[5], issues);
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
			// the id is the object_id, which names the run lock
			result.add(new Inspection(metadata, new TableIdentity((Long) row[0], table.getSchemaName(), table.getName())));
		}
		return result;
	}

	/**
	 * @param temporalType {@code sys.tables.temporal_type}: 1 history table, 2
	 *                     system-versioned table
	 * @return the kind of the table
	 */
	public RowPurgeTableMetadata.Kind kind(int temporalType, boolean memoryOptimized, boolean external,
			boolean fileTable, boolean partitioned, List<RowPurgePlanIssue> issues) {
		String reason = null;
		if (temporalType == 2) {
			reason = "a system-versioned temporal table, whose deleted rows move to its history table";
		} else if (temporalType == 1) {
			reason = "the history table of a system-versioned table";
		} else if (memoryOptimized) {
			reason = "a memory-optimized table, whose locking differs";
		} else if (external) {
			reason = "an external table";
		} else if (fileTable) {
			reason = "a FileTable";
		}
		if (reason != null) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
					"Row purge does not delete from " + reason));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		return partitioned ? RowPurgeTableMetadata.Kind.PARTITIONED : RowPurgeTableMetadata.Kind.REGULAR;
	}

	private static CascadeRule deleteRule(String rule) {
		if (rule == null) {
			return null;
		}
		return switch (rule.toUpperCase(Locale.ROOT)) {
		case "NO_ACTION" -> CascadeRule.None;
		case "CASCADE" -> CascadeRule.Cascade;
		case "SET_NULL" -> CascadeRule.SetNull;
		default -> null;
		};
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		if (schemaName == null || tableName == null) {
			return null;
		}
		try (PreparedStatement statement = connection.prepareStatement("SELECT t.object_id, s.name, t.name "
				+ "FROM sys.tables t JOIN sys.schemas s ON s.schema_id = t.schema_id WHERE s.name = ? AND t.name = ?")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(rs.getLong(1), rs.getString(2), rs.getString(3)) : null;
			}
		}
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = predicate(plan);
		List<Object> parameters = new ArrayList<>();
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(predicate.parameters());
		String hints = plan.policy().execution().skipLocked() ? " WITH (READPAST, READCOMMITTEDLOCK)" : "";
		return new RowPurgeStatement("DELETE TOP (?) FROM " + table(plan) + hints + " WHERE " + predicate.sql(),
				parameters);
	}

	@Override
	public RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode) {
		RowPurgeStatement predicate = predicate(plan);
		if (mode == CountMode.EXACT) {
			return new RowPurgeStatement("SELECT COUNT_BIG(*) FROM " + table(plan) + " WHERE " + predicate.sql(),
					predicate.parameters());
		}
		List<Object> parameters = new ArrayList<>();
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		parameters.addAll(predicate.parameters());
		return new RowPurgeStatement("SELECT COUNT_BIG(*) FROM (SELECT TOP (?) 1 AS x FROM " + table(plan) + " WHERE "
				+ predicate.sql() + ") s", parameters);
	}

	/**
	 * The shared predicate, with the cutoff of a {@code datetime} or
	 * {@code smalldatetime} column cast to the type of the column.
	 */
	RowPurgeStatement predicate(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		String type = switch (plan.target().expiryType()) {
		case DATETIME -> "datetime";
		case SMALLDATETIME -> "smalldatetime";
		default -> null;
		};
		String expiry = dialect.quoteIdentifier(plan.target().expiryColumn()) + " < ?";
		if (type == null || !predicate.sql().startsWith(expiry)) {
			return predicate;
		}
		return new RowPurgeStatement(dialect.quoteIdentifier(plan.target().expiryColumn()) + " < CAST(? AS " + type
				+ ")" + predicate.sql().substring(expiry.length()), predicate.parameters());
	}

	/**
	 * Reads the isolation level of the session and whether the database reads
	 * committed data from row versions.
	 */
	@Override
	public Map<String, String> executionSettings(Connection connection, RowPurgePlan plan) throws SQLException {
		Map<String, String> settings = new LinkedHashMap<>();
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT es.transaction_isolation_level, "
						+ "(SELECT d.is_read_committed_snapshot_on FROM sys.databases d WHERE d.database_id = DB_ID()) "
						+ "FROM sys.dm_exec_sessions es WHERE es.session_id = @@SPID")) {
			if (!rs.next()) {
				return Map.of(READ_ERROR, "the session is not visible in sys.dm_exec_sessions");
			}
			settings.put(ISOLATION, isolationName(rs.getInt(1)));
			settings.put(READ_COMMITTED_SNAPSHOT, Boolean.toString(rs.getBoolean(2)));
		} catch (SQLException e) {
			if (e.getSQLState() != null && e.getSQLState().startsWith("08")) {
				throw e;
			}
			return Map.of(READ_ERROR, String.valueOf(e.getMessage()));
		}
		return settings;
	}

	static String isolationName(int level) {
		return switch (level) {
		case 1 -> "READ UNCOMMITTED";
		case 2 -> "READ COMMITTED";
		case 3 -> "REPEATABLE READ";
		case 4 -> "SERIALIZABLE";
		case 5 -> "SNAPSHOT";
		default -> "UNSPECIFIED";
		};
	}

	/**
	 * {@code UNSAFE_EXECUTION_SETTING} when {@code skipLocked} is set and the
	 * session is not {@code READ COMMITTED} or {@code REPEATABLE READ}, or when
	 * the settings could not be read.
	 */
	@Override
	public List<RowPurgePlanIssue> executionIssues(Map<String, String> settings, RowPurgePlan plan) {
		if (!plan.policy().execution().skipLocked()) {
			return List.of();
		}
		if (settings.containsKey(READ_ERROR)) {
			return List.of(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR,
					RowPurgePlanIssue.Code.UNSAFE_EXECUTION_SETTING,
					"The isolation level of the session could not be read for skipLocked: " + settings.get(READ_ERROR)));
		}
		String isolation = settings.get(ISOLATION);
		if (!"READ COMMITTED".equals(isolation) && !"REPEATABLE READ".equals(isolation)) {
			return List.of(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR,
					RowPurgePlanIssue.Code.UNSAFE_EXECUTION_SETTING, "skipLocked uses READPAST, which SQL Server "
							+ "allows only under READ COMMITTED or REPEATABLE READ; the session is " + isolation));
		}
		return List.of();
	}

	/**
	 * Needs {@code DELETE} and {@code SELECT} on the table, as
	 * {@code HAS_PERMS_BY_NAME} resolves them through roles and groups.
	 */
	@Override
	public String permissionProblem(Connection connection, TableIdentity table) throws SQLException {
		String name = dialect.quoteIdentifier(table.schemaName()) + "." + dialect.quoteIdentifier(table.tableName());
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT HAS_PERMS_BY_NAME(?, 'OBJECT', 'DELETE'), HAS_PERMS_BY_NAME(?, 'OBJECT', 'SELECT')")) {
			statement.setString(1, name);
			statement.setString(2, name);
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
				List<String> missing = new ArrayList<>();
				if (rs.getInt(1) != 1) {
					missing.add("DELETE");
				}
				if (rs.getInt(2) != 1) {
					missing.add("SELECT");
				}
				return missing.isEmpty() ? null : "The user lacks " + String.join(", ", missing) + " on " + name;
			}
		}
	}

	@Override
	public FailureKind classify(SQLException e) {
		for (Throwable current = e; current != null; current = current.getCause()) {
			if (current instanceof SQLTimeoutException) {
				return FailureKind.STATEMENT_TIMEOUT;
			}
			if (current instanceof SQLException sql) {
				int code = sql.getErrorCode();
				String state = sql.getSQLState();
				if (code == ERROR_DEADLOCK) {
					return FailureKind.DEADLOCK;
				}
				if (code == ERROR_LOCK_TIMEOUT) {
					return FailureKind.LOCK_TIMEOUT;
				}
				// the driver reports the JDBC query timeout as HYT00 or a cancel as HY008
				if ("HYT00".equals(state) || "HY008".equals(state)) {
					return FailureKind.STATEMENT_TIMEOUT;
				}
				if (code == ERROR_REFERENCE) {
					return FailureKind.CONSTRAINT;
				}
				if (state != null && state.startsWith("08")) {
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

	/** A derived table {@code w(s, t)} of the schema and table names. */
	private static String names(int count) {
		StringBuilder builder = new StringBuilder("(VALUES ");
		for (int i = 0; i < count; i++) {
			builder.append(i == 0 ? "(?, ?)" : ", (?, ?)");
		}
		return builder.append(") AS w(s, t)").toString();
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
