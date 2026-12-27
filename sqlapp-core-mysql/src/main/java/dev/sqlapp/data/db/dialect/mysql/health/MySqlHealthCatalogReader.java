/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.health;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.health.CatalogRead;
import dev.sqlapp.data.db.health.ColumnRange;
import dev.sqlapp.data.db.health.ConstraintState;
import dev.sqlapp.data.db.health.HealthCatalogReader;
import dev.sqlapp.data.db.health.HealthCheckRules;
import dev.sqlapp.data.db.health.IndexState;
import dev.sqlapp.data.db.health.SequenceState;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Health check catalog of MySQL 5.7 and later, and the base for MariaDB. MySQL does not record whether a
 * constraint holds for the existing rows, so there is no rule for it.
 */
public class MySqlHealthCatalogReader implements HealthCatalogReader {

	static final Set<String> SYSTEM_SCHEMAS = Set.of("mysql", "sys", "performance_schema", "information_schema");

	protected static final String USER_TABLES = "TABLE_SCHEMA NOT IN ('mysql', 'sys', 'performance_schema', "
			+ "'information_schema')";

	static final String HIDDEN_OBJECTS = "The user is not known to have SELECT on every database, and the server "
			+ "leaves out tables without a privilege without notice. Grant SELECT on *.*, or set schemas to "
			+ "databases on which the user has SELECT.";

	static final String GROUP_COUNTER = "The column is numbered separately for each value of the columns before it "
			+ "in its index, and the catalog has no next value for it.";

	/** From 8.0 the server returns next values that are up to this number of seconds old. */
	private static final String EXPIRY = "information_schema_stats_expiry";

	/** The views are read one by one: 5.7 opens every table for each view of a join. */
	private static final String COLUMNS = "SELECT TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME, DATA_TYPE, COLUMN_TYPE "
			+ "FROM information_schema.COLUMNS WHERE EXTRA LIKE '%auto_increment%' AND " + USER_TABLES
			+ " ORDER BY TABLE_SCHEMA, TABLE_NAME";

	private static final String TABLES = "SELECT TABLE_SCHEMA, TABLE_NAME, ENGINE, TABLE_ROWS, AUTO_INCREMENT, "
			+ "TABLE_COMMENT FROM information_schema.TABLES WHERE TABLE_TYPE IN ('BASE TABLE', "
			+ "'SYSTEM VERSIONED') AND " + USER_TABLES;

	private static final String LEADING_COLUMNS = "SELECT TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME "
			+ "FROM information_schema.STATISTICS WHERE SEQ_IN_INDEX = 1 AND " + USER_TABLES;

	private static final String INDEXES = "SELECT TABLE_SCHEMA, TABLE_NAME, INDEX_NAME, COMMENT "
			+ "FROM information_schema.STATISTICS WHERE SEQ_IN_INDEX = 1 AND " + USER_TABLES
			+ " ORDER BY TABLE_SCHEMA, TABLE_NAME, INDEX_NAME";

	/** The column exists from 8.0.16, the first version with check constraints. */
	private static final String ENFORCED = "SELECT COUNT(*) FROM information_schema.COLUMNS "
			+ "WHERE TABLE_SCHEMA = 'information_schema' AND TABLE_NAME = 'TABLE_CONSTRAINTS' "
			+ "AND COLUMN_NAME = 'ENFORCED'";

	private static final String CONSTRAINTS = "SELECT TABLE_SCHEMA, TABLE_NAME, CONSTRAINT_NAME, ENFORCED "
			+ "FROM information_schema.TABLE_CONSTRAINTS WHERE CONSTRAINT_TYPE = 'CHECK' AND " + USER_TABLES
			+ " ORDER BY TABLE_SCHEMA, TABLE_NAME, CONSTRAINT_NAME";

	@Override
	public Set<String> supportedRules() {
		return Set.of(HealthCheckRules.SEQUENCE_USAGE_WARNING.id(), HealthCheckRules.SEQUENCE_USAGE_ERROR.id(),
				HealthCheckRules.DISABLED_INDEX.id(), HealthCheckRules.CONSTRAINT_NOT_ENFORCED.id());
	}

	private record Table(String engine, boolean readable, BigDecimal next, String comment) {
	}

	@Override
	public CatalogRead<SequenceState> readSequences(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final List<SequenceState> states = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			final List<ColumnRange> columns = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery(COLUMNS)) {
				while (rs.next()) {
					columns.add(column(rs.getString("TABLE_SCHEMA"), rs.getString("TABLE_NAME"),
							rs.getString("COLUMN_NAME"), rs.getString("DATA_TYPE"), rs.getString("COLUMN_TYPE")));
				}
			}
			final BigDecimal increment = new BigDecimal(variable(statement, "GLOBAL", "auto_increment_increment"));
			if (!columns.isEmpty()) {
				final Map<List<String>, Table> tables = currentTables(statement);
				final Set<List<String>> leading = tables.values().stream().allMatch(MySqlHealthCatalogReader::isInnoDb)
						? null
						: leadingColumns(statement);
				for (final ColumnRange column : columns) {
					final Table table = tables.get(List.of(column.schema(), column.table()));
					// null when the table was dropped in between
					if (table != null) {
						states.add(state(column, increment, table, isInnoDb(table)
								|| leading.contains(List.of(column.schema(), column.table(), column.column()))));
					}
				}
			}
			final List<String> sources = new ArrayList<>(List.of("information_schema.COLUMNS",
					"information_schema.TABLES", "information_schema.STATISTICS"));
			addSequences(statement, increment, states, sources);
			return read(statement, states, sources);
		}
	}

	/**
	 * Adds the sequences. MySQL has none.
	 *
	 * @param increment global {@code auto_increment_increment}
	 * @param states    states to add to
	 * @param sources   sources to add to
	 */
	protected void addSequences(final Statement statement, final BigDecimal increment,
			final List<SequenceState> states, final List<String> sources) throws SQLException {
		// no sequences
	}

	private static SequenceState state(final ColumnRange column, final BigDecimal increment, final Table table,
			final boolean leading) {
		String unread = null;
		if (!leading) {
			unread = GROUP_COUNTER;
		} else if (!table.readable) {
			unread = "The server cannot read the table: " + table.comment;
		}
		// Without a value, no row was inserted since the table was created.
		final BigDecimal next = table.next == null ? BigDecimal.ONE : table.next;
		return new SequenceState(
				new DiagnosticTarget(null, column.schema(), "COLUMN", column.table(), column.column()), BigDecimal.ONE,
				column.min(), column.max(), increment, false, unread == null ? next : null, unread, List.of(), true);
	}

	private static boolean isInnoDb(final Table table) {
		return "InnoDB".equals(table.engine);
	}

	/** Reads the tables without the cache of the statistics, which is per session. */
	private static Map<List<String>, Table> currentTables(final Statement statement) throws SQLException {
		final String expiry = variable(statement, "SESSION", EXPIRY);
		if (expiry == null || "0".equals(expiry)) {
			return tables(statement);
		}
		statement.execute("SET SESSION " + EXPIRY + " = 0");
		try {
			return tables(statement);
		} finally {
			statement.execute("SET SESSION " + EXPIRY + " = " + Long.parseLong(expiry));
		}
	}

	private static Map<List<String>, Table> tables(final Statement statement) throws SQLException {
		final Map<List<String>, Table> tables = new HashMap<>();
		try (ResultSet rs = statement.executeQuery(TABLES)) {
			while (rs.next()) {
				final String engine = rs.getString("ENGINE");
				tables.put(List.of(rs.getString("TABLE_SCHEMA"), rs.getString("TABLE_NAME")),
						new Table(engine, engine != null && rs.getString("TABLE_ROWS") != null,
								rs.getBigDecimal("AUTO_INCREMENT"), rs.getString("TABLE_COMMENT")));
			}
		}
		return tables;
	}

	private static Set<List<String>> leadingColumns(final Statement statement) throws SQLException {
		final Set<List<String>> columns = new HashSet<>();
		try (ResultSet rs = statement.executeQuery(LEADING_COLUMNS)) {
			while (rs.next()) {
				final String column = rs.getString("COLUMN_NAME");
				if (column != null) {
					columns.add(List.of(rs.getString("TABLE_SCHEMA"), rs.getString("TABLE_NAME"), column));
				}
			}
		}
		return columns;
	}

	/** The range of a column with an integer or floating point type. */
	protected static ColumnRange column(final String schema, final String table, final String column, final String dataType,
			final String columnType) {
		final String type = dataType.toLowerCase(Locale.ROOT);
		final int bits = switch (type) {
		case "tinyint" -> 8;
		case "smallint" -> 16;
		case "mediumint" -> 24;
		case "int" -> 32;
		case "bigint" -> 64;
		// The largest whole numbers up to which the server counts.
		case "float" -> 25;
		case "double" -> 54;
		default -> throw new IllegalArgumentException("Unexpected AUTO_INCREMENT type: " + columnType);
		};
		if (columnType.toLowerCase(Locale.ROOT).contains("unsigned") && bits != 25 && bits != 54) {
			return new ColumnRange(schema, table, column, type + " unsigned", BigDecimal.ZERO,
					new BigDecimal(BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE)));
		}
		return ColumnRange.signed(schema, table, column, type, bits);
	}

	/** Only MyISAM, and Aria of MariaDB, can disable an index. An invisible index is up to date and is a decision. */
	@Override
	public CatalogRead<IndexState> readIndexes(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final List<IndexState> states = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(INDEXES)) {
				while (rs.next()) {
					final boolean disabled = "disabled".equals(rs.getString("COMMENT"));
					states.add(new IndexState(
							new DiagnosticTarget(null, rs.getString("TABLE_SCHEMA"), "INDEX",
									rs.getString("TABLE_NAME"), rs.getString("INDEX_NAME")),
							disabled ? IndexState.Status.DISABLED : IndexState.Status.USABLE,
							disabled ? "ALTER TABLE ... DISABLE KEYS switched it off, for example in a load that did "
									+ "not finish." : null,
							disabled ? "Run ALTER TABLE ... ENABLE KEYS." : null));
				}
			}
			return read(statement, states, List.of("information_schema.STATISTICS"));
		}
	}

	@Override
	public CatalogRead<ConstraintState> readConstraints(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final List<ConstraintState> states = new ArrayList<>();
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			final boolean checks;
			try (ResultSet rs = statement.executeQuery(ENFORCED)) {
				rs.next();
				checks = rs.getInt(1) > 0;
			}
			if (checks) {
				try (ResultSet rs = statement.executeQuery(CONSTRAINTS)) {
					while (rs.next()) {
						final boolean enforced = "YES".equals(rs.getString("ENFORCED"));
						states.add(new ConstraintState(
								new DiagnosticTarget(null, rs.getString("TABLE_SCHEMA"), "CONSTRAINT",
										rs.getString("TABLE_NAME"), rs.getString("CONSTRAINT_NAME")),
								"check",
								enforced ? ConstraintState.Status.VALID : ConstraintState.Status.NOT_ENFORCED,
								enforced ? null
										: "Check that this is intended; otherwise run ALTER TABLE ... ALTER CHECK ... "
												+ "ENFORCED, which fails when a row violates it."));
					}
				}
			}
			return read(statement, states, List.of("information_schema.TABLE_CONSTRAINTS"));
		}
	}

	/** Adds what the user is known to see. */
	private static <T> CatalogRead<T> read(final Statement statement, final List<T> states,
			final List<String> sources) throws SQLException {
		final List<String> grants = strings(statement, "SHOW GRANTS");
		final MySqlVisibleSchemas visible = new MySqlVisibleSchemas(grants,
				"ON".equalsIgnoreCase(variable(statement, "GLOBAL", "partial_revokes")));
		if (visible.isEverySchema(SYSTEM_SCHEMAS)) {
			return new CatalogRead<>(states, sources, null);
		}
		final Set<String> complete = new HashSet<>();
		for (final String schema : strings(statement, "SELECT SCHEMA_NAME FROM information_schema.SCHEMATA")) {
			if (visible.includes(schema)) {
				complete.add(schema);
			}
		}
		return new CatalogRead<>(states, sources, HIDDEN_OBJECTS, complete);
	}

	private static List<String> strings(final Statement statement, final String sql) throws SQLException {
		final List<String> values = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				values.add(rs.getString(1));
			}
		}
		return values;
	}

	/** The value of a variable, or {@code null} when this version does not have it. */
	private static String variable(final Statement statement, final String scope, final String name)
			throws SQLException {
		try (ResultSet rs = statement
				.executeQuery("SHOW " + scope + " VARIABLES WHERE Variable_name = '" + name + "'")) {
			return rs.next() ? rs.getString(2) : null;
		}
	}
}
