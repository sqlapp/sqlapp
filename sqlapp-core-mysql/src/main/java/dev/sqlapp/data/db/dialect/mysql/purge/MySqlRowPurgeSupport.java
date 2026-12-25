/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.purge;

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
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge on MySQL 8.0 and later.
 * <p>
 * A batch is {@code DELETE FROM db.t WHERE <predicate> LIMIT ?}: the predicate
 * is on the deleted rows themselves, so no unique key is needed, and InnoDB
 * checks it again on each row it locks. There is no {@code ORDER BY}; the
 * optimizer chooses the access path. Regular and partitioned InnoDB tables are
 * supported; other engines are {@code UNSUPPORTED}, because they cannot roll a
 * batch back. {@code skipLocked} is not supported.
 * </p>
 * <p>
 * An unordered {@code DELETE ... LIMIT} is unsafe for statement-based
 * replication. When the session writes the binary log ({@code log_bin} and
 * {@code sql_log_bin} on) in {@code STATEMENT} format, the plan fails with
 * {@code UNSAFE_EXECUTION_SETTING}; {@code ROW} and {@code MIXED} are accepted.
 * The settings are read on the planning connection and again on the connection
 * of the apply, and are part of the state fingerprint.
 * </p>
 * <p>
 * The metadata of every table is read with four {@code information_schema}
 * queries, whatever the number of tables. Expiry columns of type
 * {@code TIMESTAMP} are not supported ({@code UNSUPPORTED_COLUMN_TYPE}): the
 * type stores an instant, and a local cutoff would be read in the session time
 * zone. Use {@code DATETIME} or {@code DATE}.
 * </p>
 */
public class MySqlRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of MySQL. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("mysql-delete-limit",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, true);

	/** Names of {@link #executionSettings}. */
	static final String LOG_BIN = "log_bin";
	static final String SQL_LOG_BIN = "sql_log_bin";
	static final String BINLOG_FORMAT = "binlog_format";
	/** Set instead of the settings when they cannot be read. */
	static final String READ_ERROR = "readError";

	private static final int ER_LOCK_WAIT_TIMEOUT = 1205;
	private static final int ER_LOCK_DEADLOCK = 1213;
	private static final int ER_QUERY_INTERRUPTED = 1317;
	private static final int ER_QUERY_TIMEOUT = 3024;
	private static final int ER_FILSORT_ABORT = 1028;
	private static final int ER_ROW_IS_REFERENCED = 1451;

	protected final Dialect dialect;

	public MySqlRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	/**
	 * @return product name for messages
	 */
	protected String productLabel() {
		return "MySQL";
	}

	/**
	 * @return the batch strategy, recorded in plans and run records
	 */
	public RowPurgeBatchStrategy strategy() {
		return STRATEGY;
	}

	/**
	 * @return expression of {@code information_schema.STATISTICS} that is
	 *         {@code 'YES'} when the optimizer may use the index
	 */
	protected String indexVisibleExpression(Connection connection) throws SQLException {
		return "IS_VISIBLE";
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		String in = in(tables.size());
		Map<String, String[]> found = new HashMap<>();
		query(connection,
				"SELECT TABLE_SCHEMA, TABLE_NAME, TABLE_TYPE, ENGINE, CREATE_OPTIONS "
						+ "FROM information_schema.TABLES WHERE (TABLE_SCHEMA, TABLE_NAME) IN " + in,
				tables, rs -> found.put(key(rs.getString(1), rs.getString(2)),
						new String[] { rs.getString(3), rs.getString(4), rs.getString(5) }));
		// an index is usable when each of its key parts is in a visible B-tree
		Map<String, Set<String>> btree = new HashMap<>();
		Map<String, Set<String>> other = new HashMap<>();
		query(connection,
				"SELECT TABLE_SCHEMA, TABLE_NAME, INDEX_NAME, INDEX_TYPE, " + indexVisibleExpression(connection)
						+ " FROM information_schema.STATISTICS " + "WHERE (TABLE_SCHEMA, TABLE_NAME) IN " + in,
				tables, rs -> {
					String key = key(rs.getString(1), rs.getString(2));
					boolean usable = "BTREE".equalsIgnoreCase(rs.getString(4))
							&& "YES".equalsIgnoreCase(rs.getString(5));
					(usable ? btree : other).computeIfAbsent(key, k -> new HashSet<>()).add(rs.getString(3));
				});
		Map<String, List<ForeignKeyConstraint>> incoming = new HashMap<>();
		query(connection,
				"SELECT UNIQUE_CONSTRAINT_SCHEMA, REFERENCED_TABLE_NAME, CONSTRAINT_NAME, "
						+ "CONSTRAINT_SCHEMA, TABLE_NAME, DELETE_RULE FROM information_schema.REFERENTIAL_CONSTRAINTS "
						+ "WHERE (UNIQUE_CONSTRAINT_SCHEMA, REFERENCED_TABLE_NAME) IN " + in,
				tables, rs -> {
					ForeignKeyConstraint fk = new ForeignKeyConstraint(rs.getString(3));
					fk.setSchemaName(rs.getString(4));
					fk.setTableName(rs.getString(5));
					fk.setDeleteRule(deleteRule(rs.getString(6)));
					incoming.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>()).add(fk);
				});
		Map<String, List<String>> triggers = new HashMap<>();
		query(connection,
				"SELECT EVENT_OBJECT_SCHEMA, EVENT_OBJECT_TABLE, TRIGGER_NAME FROM information_schema.TRIGGERS "
						+ "WHERE EVENT_MANIPULATION = 'DELETE' AND (EVENT_OBJECT_SCHEMA, EVENT_OBJECT_TABLE) IN " + in,
				tables, rs -> triggers.computeIfAbsent(key(rs.getString(1), rs.getString(2)), k -> new ArrayList<>())
						.add(rs.getString(3)));
		List<Inspection> result = new ArrayList<>();
		for (Table table : tables) {
			String key = key(table.getSchemaName(), table.getName());
			String[] row = found.get(key);
			if (row == null) {
				continue;
			}
			List<RowPurgePlanIssue> issues = new ArrayList<>();
			RowPurgeTableMetadata.Kind kind = kind(row[0], row[1], row[2], issues);
			Set<String> usable = new HashSet<>(btree.getOrDefault(key, Set.of()));
			usable.removeAll(other.getOrDefault(key, Set.of()));
			Set<String> rangeIndexes = new HashSet<>();
			for (Index index : table.getIndexes()) {
				if (usable.contains(index.getName())) {
					rangeIndexes.add(index.getName());
				}
			}
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, kind,
					kind == RowPurgeTableMetadata.Kind.UNSUPPORTED ? null : strategy(), rangeIndexes,
					incoming.getOrDefault(key, List.of()), triggers.getOrDefault(key, List.of()), issues);
			// no id of a MySQL table is kept; the run lock is named by database and table,
			// as in partition maintenance
			result.add(new Inspection(metadata, new TableIdentity(0, table.getSchemaName(), table.getName())));
		}
		return result;
	}

	/**
	 * @param type    {@code TABLE_TYPE}
	 * @param engine  {@code ENGINE}
	 * @param options {@code CREATE_OPTIONS}
	 * @param issues  diagnostics to add to
	 * @return the kind of the table
	 */
	public RowPurgeTableMetadata.Kind kind(String type, String engine, String options, List<RowPurgePlanIssue> issues) {
		if (!"BASE TABLE".equalsIgnoreCase(type)) {
			issues.add(error(RowPurgePlanIssue.Code.UNSUPPORTED,
					"Row purge deletes only from base tables, not from a " + type));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		if (!"InnoDB".equalsIgnoreCase(engine)) {
			issues.add(error(RowPurgePlanIssue.Code.UNSUPPORTED, "Row purge needs the InnoDB engine, "
					+ "which rolls a failed batch back; the table uses " + engine));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		return options != null && options.toLowerCase(Locale.ROOT).contains("partitioned")
				? RowPurgeTableMetadata.Kind.PARTITIONED
				: RowPurgeTableMetadata.Kind.REGULAR;
	}

	private static CascadeRule deleteRule(String rule) {
		if (rule == null) {
			return null;
		}
		return switch (rule.toUpperCase(Locale.ROOT)) {
		case "NO ACTION" -> CascadeRule.None;
		case "RESTRICT" -> CascadeRule.Restrict;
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
		try (PreparedStatement statement = connection.prepareStatement("SELECT TABLE_SCHEMA, TABLE_NAME "
				+ "FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND TABLE_TYPE = 'BASE TABLE'")) {
			statement.setString(1, schemaName);
			statement.setString(2, tableName);
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? new TableIdentity(0, rs.getString(1), rs.getString(2)) : null;
			}
		}
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("DELETE FROM " + table(plan) + " WHERE " + predicate.sql() + " LIMIT ?",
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

	/**
	 * Reads whether this session writes the binary log, and in which format.
	 */
	@Override
	public Map<String, String> executionSettings(Connection connection, RowPurgePlan plan) throws SQLException {
		Map<String, String> settings = new LinkedHashMap<>();
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement
						.executeQuery("SELECT @@GLOBAL.log_bin, @@SESSION.sql_log_bin, @@SESSION.binlog_format")) {
			rs.next();
			settings.put(LOG_BIN, normalize(rs.getString(1)));
			settings.put(SQL_LOG_BIN, normalize(rs.getString(2)));
			settings.put(BINLOG_FORMAT, rs.getString(3) == null ? null : rs.getString(3).toUpperCase(Locale.ROOT));
		} catch (SQLException e) {
			if (e.getSQLState() != null && e.getSQLState().startsWith("08")) {
				throw e;
			}
			return Map.of(READ_ERROR, String.valueOf(e.getMessage()));
		}
		return settings;
	}

	/**
	 * {@code UNSAFE_EXECUTION_SETTING} when the session logs statements in
	 * {@code STATEMENT} format, or when the settings could not be read.
	 */
	@Override
	public List<RowPurgePlanIssue> executionIssues(Map<String, String> settings, RowPurgePlan plan) {
		if (settings.containsKey(READ_ERROR)) {
			return List.of(error(RowPurgePlanIssue.Code.UNSAFE_EXECUTION_SETTING,
					"The binary log settings of the session could not be read: " + settings.get(READ_ERROR)));
		}
		boolean logging = "1".equals(settings.get(LOG_BIN)) && "1".equals(settings.get(SQL_LOG_BIN));
		if (logging && "STATEMENT".equals(settings.get(BINLOG_FORMAT))) {
			return List.of(error(RowPurgePlanIssue.Code.UNSAFE_EXECUTION_SETTING, "The session writes "
					+ "the binary log in STATEMENT format, for which an unordered DELETE ... LIMIT is unsafe: replicas "
					+ "may delete other rows. Use binlog_format ROW or MIXED for the connection of row purge"));
		}
		return List.of();
	}

	/**
	 * {@code ON}, {@code 1} and {@code true} become {@code 1}, others {@code 0}.
	 */
	private static String normalize(String value) {
		if (value == null) {
			return null;
		}
		String upper = value.trim().toUpperCase(Locale.ROOT);
		return upper.equals("1") || upper.equals("ON") || upper.equals("TRUE") ? "1" : "0";
	}

	@Override
	public FailureKind classify(SQLException e) {
		int code = e.getErrorCode();
		if (code == ER_LOCK_WAIT_TIMEOUT) {
			return FailureKind.LOCK_TIMEOUT;
		}
		if (code == ER_LOCK_DEADLOCK) {
			return FailureKind.DEADLOCK;
		}
		if (code == ER_QUERY_TIMEOUT || code == ER_QUERY_INTERRUPTED || code == ER_FILSORT_ABORT
				|| e instanceof SQLTimeoutException) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		if (code == ER_ROW_IS_REFERENCED) {
			return FailureKind.CONSTRAINT;
		}
		return RowPurgeSupport.super.classify(e);
	}

	protected static RowPurgePlanIssue error(RowPurgePlanIssue.Code code, String message) {
		return new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, code, message);
	}

	protected String table(RowPurgePlan plan) {
		return dialect.quoteIdentifier(plan.target().schemaName()) + "."
				+ dialect.quoteIdentifier(plan.target().tableName());
	}

	protected static String key(String schema, String table) {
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
	protected interface RowHandler {
		void row(ResultSet rs) throws SQLException;
	}

	protected static void query(Connection connection, String sql, List<Table> tables, RowHandler handler)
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
