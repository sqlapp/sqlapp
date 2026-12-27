/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.health;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.mysql.health.MySqlHealthCatalogReader;
import dev.sqlapp.data.db.health.CatalogRead;
import dev.sqlapp.data.db.health.ColumnRange;
import dev.sqlapp.data.db.health.HealthCheckRules;
import dev.sqlapp.data.db.health.IndexState;
import dev.sqlapp.data.db.health.SequenceState;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Health check catalog of MariaDB 10.5 and later. In addition to MySQL it has
 * sequences, and it has no constraint that is not enforced.
 */
public class MariadbHealthCatalogReader extends MySqlHealthCatalogReader {

	static final String NO_PRIVILEGE = "The next value cannot be read without the SELECT privilege on the sequence.";

	/** SELECT denied on a table, and access denied to a database. */
	private static final Set<Integer> PERMISSION_ERRORS = Set.of(1044, 1142);

	private static final Set<Integer> DROPPED_ERRORS = Set.of(1049, 1146);

	/** Sequences read by one statement. */
	private static final int BATCH_SIZE = 100;

	private static final String SEQUENCES = "SELECT TABLE_SCHEMA, TABLE_NAME FROM information_schema.TABLES "
			+ "WHERE TABLE_TYPE = 'SEQUENCE' AND " + USER_TABLES + " ORDER BY TABLE_SCHEMA, TABLE_NAME";

	static final String HIDDEN_COLUMNS = "The server does not show the columns of the table. MariaDB 10.5 hides them "
			+ "without the SELECT and INSERT privileges on every sequence that a default of the table uses.";

	/** Each table has a column, so a table without one here is hidden. */
	private static final String TABLES_WITH_COLUMNS = "SELECT DISTINCT TABLE_SCHEMA, TABLE_NAME "
			+ "FROM information_schema.COLUMNS WHERE " + USER_TABLES;

	/** TABLE_ROWS makes the server return the tables that it cannot open. */
	private static final String TABLE_NAMES = "SELECT TABLE_SCHEMA, TABLE_NAME, TABLE_ROWS "
			+ "FROM information_schema.TABLES WHERE TABLE_TYPE IN ('BASE TABLE', 'SYSTEM VERSIONED') AND " + USER_TABLES
			+ " ORDER BY TABLE_SCHEMA, TABLE_NAME";

	/**
	 * A table that the server cannot open has no indexes in the catalog. 10.5 does not open a table for a user without INSERT on a sequence
	 * that one of its defaults uses, unless its definition is cached; its columns are
	 * hidden even then. The comment is the error.
	 */
	private static final String UNREADABLE = "SELECT TABLE_SCHEMA, TABLE_NAME, TABLE_ROWS, "
			+ "TABLE_COMMENT FROM information_schema.TABLES WHERE TABLE_TYPE = 'BASE TABLE' AND ENGINE IS NULL "
			+ "AND TABLE_ROWS IS NULL AND " + USER_TABLES
			+ " ORDER BY TABLE_SCHEMA, TABLE_NAME";

	private static final String DEFAULTS = "SELECT TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME, DATA_TYPE, COLUMN_TYPE, "
			+ "NUMERIC_PRECISION, NUMERIC_SCALE, COLUMN_DEFAULT FROM information_schema.COLUMNS "
			+ "WHERE COLUMN_DEFAULT LIKE '%nextval(%' AND " + USER_TABLES
			+ " ORDER BY TABLE_SCHEMA, TABLE_NAME, ORDINAL_POSITION";

	private static final Pattern NEXTVAL = Pattern
			.compile("\\bnextval\\((?:([`\"])((?:(?!\\1).|\\1\\1)+)\\1\\.)?([`\"])((?:(?!\\3).|\\3\\3)+)\\3\\)");

	private static final Set<String> INTEGERS = Set.of("tinyint", "smallint", "mediumint", "int", "bigint");

	@Override
	public Set<String> supportedRules() {
		return Set.of(HealthCheckRules.SEQUENCE_USAGE_WARNING.id(), HealthCheckRules.SEQUENCE_USAGE_ERROR.id(),
				HealthCheckRules.DISABLED_INDEX.id());
	}

	@Override
	protected void addSequences(final Statement statement, final BigDecimal increment,
			final List<SequenceState> states, final List<String> sources) throws SQLException {
		final Set<List<String>> shown = new HashSet<>(names(statement, TABLES_WITH_COLUMNS));
		for (final List<String> table : names(statement, TABLE_NAMES)) {
			if (!shown.contains(table)) {
				states.add(unread(new DiagnosticTarget(null, table.get(0), "TABLE", null, table.get(1)),
						HIDDEN_COLUMNS));
			}
		}
		final List<List<String>> names = names(statement, SEQUENCES);
		if (names.isEmpty()) {
			return;
		}
		sources.add("the sequences");
		final Map<List<String>, List<ColumnRange>> columns = columns(statement);
		for (int i = 0; i < names.size(); i += BATCH_SIZE) {
			read(statement, names.subList(i, Math.min(i + BATCH_SIZE, names.size())), increment, columns, states);
		}
	}

	@Override
	public CatalogRead<IndexState> readIndexes(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final CatalogRead<IndexState> read = super.readIndexes(connection, timeoutSeconds);
		final List<IndexState> states = new ArrayList<>(read.objects());
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			unreadable(statement).forEach(
					(table, error) -> states.add(new IndexState(table, IndexState.Status.UNREADABLE, error)));
		}
		return new CatalogRead<>(states, read.sources(), read.incompleteReason(), read.completeSchemas());
	}

	private static Map<DiagnosticTarget, String> unreadable(final Statement statement) throws SQLException {
		final Map<DiagnosticTarget, String> tables = new LinkedHashMap<>();
		try (ResultSet rs = statement.executeQuery(UNREADABLE)) {
			while (rs.next()) {
				tables.put(new DiagnosticTarget(null, rs.getString("TABLE_SCHEMA"), "TABLE", null,
						rs.getString("TABLE_NAME")), "The server reports: " + rs.getString("TABLE_COMMENT"));
			}
		}
		return tables;
	}

	/** A state without a value. */
	private static SequenceState unread(final DiagnosticTarget target, final String reason) {
		return new SequenceState(target, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, false, null,
				reason, List.of(), false);
	}

	private static List<List<String>> names(final Statement statement, final String sql) throws SQLException {
		final List<List<String>> names = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				names.add(List.of(rs.getString(1), rs.getString(2)));
			}
		}
		return names;
	}

	private static Map<List<String>, List<ColumnRange>> columns(final Statement statement) throws SQLException {
		final Map<List<String>, List<ColumnRange>> columns = new HashMap<>();
		try (ResultSet rs = statement.executeQuery(DEFAULTS)) {
			while (rs.next()) {
				final String schema = rs.getString("TABLE_SCHEMA");
				final ColumnRange column = range(schema, rs.getString("TABLE_NAME"), rs.getString("COLUMN_NAME"),
						rs.getString("DATA_TYPE"), rs.getString("COLUMN_TYPE"), rs.getInt("NUMERIC_PRECISION"),
						rs.getInt("NUMERIC_SCALE"));
				for (final List<String> sequence : sequences(rs.getString("COLUMN_DEFAULT"), schema)) {
					columns.computeIfAbsent(sequence, key -> new ArrayList<>()).add(column);
				}
			}
		}
		return columns;
	}

	/** Schema and name of the sequences in a default, which the server stores quoted. */
	static Set<List<String>> sequences(final String expression, final String schema) {
		final Set<List<String>> sequences = new LinkedHashSet<>();
		final Matcher matcher = NEXTVAL.matcher(expression);
		while (matcher.find()) {
			sequences.add(List.of(
					matcher.group(2) == null ? schema : unquote(matcher.group(2), matcher.group(1)),
					unquote(matcher.group(4), matcher.group(3))));
		}
		return sequences;
	}

	private static String unquote(final String name, final String quote) {
		return name.replace(quote + quote, quote);
	}

	static ColumnRange range(final String schema, final String table, final String column, final String dataType,
			final String columnType, final int precision, final int scale) {
		final String type = dataType.toLowerCase(Locale.ROOT);
		if (INTEGERS.contains(type)) {
			return column(schema, table, column, dataType, columnType);
		}
		return "decimal".equals(type)
				? ColumnRange.digits(schema, table, column, "decimal(" + precision + "," + scale + ")", precision - scale)
				: ColumnRange.unlimited(schema, table, column, type);
	}

	/**
	 * The state of a sequence is only in the sequence itself. One statement reads
	 * many of them; it fails as a whole when one cannot be read, and is then
	 * divided, so that a few of these need only a few more statements.
	 */
	private static void read(final Statement statement, final List<List<String>> names, final BigDecimal increment,
			final Map<List<String>, List<ColumnRange>> columns, final List<SequenceState> states) throws SQLException {
		try (ResultSet rs = statement.executeQuery(sequenceSql(names))) {
			while (rs.next()) {
				final List<String> name = names.get(rs.getInt("position"));
				final BigDecimal step = rs.getBigDecimal("increment");
				states.add(new SequenceState(target(name), rs.getBigDecimal("start_value"),
						rs.getBigDecimal("minimum_value"), rs.getBigDecimal("maximum_value"),
						// 0 stands for auto_increment_increment
						step.signum() == 0 ? increment : step, rs.getInt("cycle_option") != 0,
						rs.getBigDecimal("next_not_cached_value"), null, columns.getOrDefault(name, List.of()), false));
			}
		} catch (final SQLException e) {
			final boolean denied = PERMISSION_ERRORS.contains(e.getErrorCode());
			if (!denied && !DROPPED_ERRORS.contains(e.getErrorCode())) {
				throw e;
			}
			if (names.size() > 1) {
				final int half = names.size() / 2;
				read(statement, names.subList(0, half), increment, columns, states);
				read(statement, names.subList(half, names.size()), increment, columns, states);
			} else if (denied) {
				states.add(unread(target(names.getFirst()), NO_PRIVILEGE));
			}
		}
	}

	private static DiagnosticTarget target(final List<String> name) {
		return new DiagnosticTarget(null, name.get(0), "SEQUENCE", null, name.get(1));
	}

	static String sequenceSql(final List<List<String>> names) {
		final StringBuilder sql = new StringBuilder();
		for (int i = 0; i < names.size(); i++) {
			sql.append(i == 0 ? "" : " UNION ALL ").append("SELECT ").append(i)
					.append(" AS position, next_not_cached_value, minimum_value, maximum_value, start_value, increment, "
							+ "cycle_option FROM ")
					.append(quote(names.get(i).get(0))).append('.').append(quote(names.get(i).get(1)));
		}
		return sql.toString();
	}

	private static String quote(final String name) {
		return "`" + name.replace("`", "``") + "`";
	}
}
