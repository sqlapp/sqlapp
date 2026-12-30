/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.health;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.health.CatalogRead;
import dev.sqlapp.data.db.health.ColumnRange;
import dev.sqlapp.data.db.health.HealthCatalogReader;
import dev.sqlapp.data.db.health.HealthCheckRules;
import dev.sqlapp.data.db.health.IndexState;
import dev.sqlapp.data.db.health.SequenceState;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Health check catalog of TiDB 7.5 and later.
 * <p>
 * TiDB checks {@code AUTO_INCREMENT} columns via {@code information_schema.COLUMNS}
 * and {@code information_schema.TABLES}. User sequences are read from
 * {@code information_schema.SEQUENCES} and reported as unread because TiDB does
 * not expose the current sequence position in the catalog. TiDB has no disabled
 * indexes ({@code DISABLE KEYS}) and does not report {@code TABLE_CONSTRAINTS.ENFORCED},
 * so only the sequence usage rules are supported.
 */
public class TiDbHealthCatalogReader implements HealthCatalogReader {

	static final Set<String> SYSTEM_SCHEMAS = Set.of("mysql", "sys", "performance_schema", "information_schema",
			"metrics_schema");

	private static final String USER_TABLES = "LOWER(TABLE_SCHEMA) NOT IN ('mysql', 'sys', 'performance_schema', "
			+ "'information_schema', 'metrics_schema')";

	private static final String USER_SEQUENCES = "LOWER(SEQUENCE_SCHEMA) NOT IN ('mysql', 'sys', 'performance_schema', "
			+ "'information_schema', 'metrics_schema')";

	static final String HIDDEN_OBJECTS = "The user is not known to have SELECT on every database, and the server "
			+ "leaves out tables without a privilege without notice. Grant SELECT on *.*, or set schemas to "
			+ "databases on which the user has SELECT.";

	static final String SEQUENCE_POSITION_UNREAD = "TiDB does not expose the current sequence position in "
			+ "information_schema.SEQUENCES.";

	private static final String COLUMNS = "SELECT TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME, DATA_TYPE, COLUMN_TYPE "
			+ "FROM information_schema.COLUMNS WHERE EXTRA LIKE '%auto_increment%' AND " + USER_TABLES
			+ " ORDER BY TABLE_SCHEMA, TABLE_NAME";

	private static final String TABLES = "SELECT TABLE_SCHEMA, TABLE_NAME, AUTO_INCREMENT "
			+ "FROM information_schema.TABLES WHERE TABLE_TYPE = 'BASE TABLE' AND " + USER_TABLES;

	private static final String SEQUENCES = "SELECT SEQUENCE_SCHEMA, SEQUENCE_NAME, START, MIN_VALUE, MAX_VALUE, "
			+ "INCREMENT, CYCLE FROM information_schema.SEQUENCES WHERE " + USER_SEQUENCES
			+ " ORDER BY SEQUENCE_SCHEMA, SEQUENCE_NAME";

	private static final Pattern GRANT = Pattern
			.compile("(GRANT|REVOKE) (.+?) ON (\\*|([`\"])((?:(?!\\4).|\\4\\4)+)\\4)\\.\\* (?:TO|FROM) .*", Pattern.DOTALL);

	@Override
	public Set<String> supportedRules() {
		return Set.of(HealthCheckRules.SEQUENCE_USAGE_WARNING.id(), HealthCheckRules.SEQUENCE_USAGE_ERROR.id());
	}

	@Override
	public CatalogRead<SequenceState> readSequences(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		final List<SequenceState> states = new ArrayList<>();
		final List<String> sources = new ArrayList<>(List.of("information_schema.COLUMNS",
				"information_schema.TABLES", "information_schema.SEQUENCES"));
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			final List<ColumnRange> columns = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery(COLUMNS)) {
				while (rs.next()) {
					columns.add(column(rs.getString("TABLE_SCHEMA"), rs.getString("TABLE_NAME"),
							rs.getString("COLUMN_NAME"), rs.getString("DATA_TYPE"), rs.getString("COLUMN_TYPE")));
				}
			}
			final String incValue = variable(statement, "GLOBAL", "auto_increment_increment");
			final BigDecimal increment = incValue == null ? BigDecimal.ONE : new BigDecimal(incValue);
			if (!columns.isEmpty()) {
				final Map<List<String>, BigDecimal> autoIncrements = autoIncrements(statement);
				for (final ColumnRange column : columns) {
					final List<String> key = List.of(column.schema(), column.table());
					if (autoIncrements.containsKey(key)) {
						final BigDecimal next = autoIncrements.get(key);
						states.add(new SequenceState(
								new DiagnosticTarget(null, column.schema(), "COLUMN", column.table(), column.column()),
								BigDecimal.ONE, column.min(), column.max(), increment, false,
								next == null ? BigDecimal.ONE : next, null, List.of(), true));
					}
				}
			}
			try (ResultSet rs = statement.executeQuery(SEQUENCES)) {
				while (rs.next()) {
					final String schema = rs.getString("SEQUENCE_SCHEMA");
					final String name = rs.getString("SEQUENCE_NAME");
					states.add(new SequenceState(
							new DiagnosticTarget(null, schema, "SEQUENCE", null, name),
							rs.getBigDecimal("START"), rs.getBigDecimal("MIN_VALUE"), rs.getBigDecimal("MAX_VALUE"),
							rs.getBigDecimal("INCREMENT"), rs.getInt("CYCLE") != 0,
							null, SEQUENCE_POSITION_UNREAD, List.of(), false));
				}
			}
			return read(statement, states, sources);
		}
	}

	@Override
	public CatalogRead<IndexState> readIndexes(final Connection connection, final int timeoutSeconds)
			throws SQLException {
		return new CatalogRead<>(List.of(), List.of(), null);
	}

	private static Map<List<String>, BigDecimal> autoIncrements(final Statement statement) throws SQLException {
		final Map<List<String>, BigDecimal> result = new HashMap<>();
		try (ResultSet rs = statement.executeQuery(TABLES)) {
			while (rs.next()) {
				result.put(List.of(rs.getString("TABLE_SCHEMA"), rs.getString("TABLE_NAME")),
						rs.getBigDecimal("AUTO_INCREMENT"));
			}
		}
		return result;
	}

	/** The range of a column with an integer or floating point type. */
	static ColumnRange column(final String schema, final String table, final String column, final String dataType,
			final String columnType) {
		final String type = dataType.toLowerCase(Locale.ROOT);
		final int bits = switch (type) {
		case "tinyint" -> 8;
		case "smallint" -> 16;
		case "mediumint" -> 24;
		case "int" -> 32;
		case "bigint" -> 64;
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

	/** Whether the grants include global SELECT on every non-system schema. */
	public static boolean hasGlobalSelect(final Collection<String> grants, final boolean partialRevokes,
			final Set<String> systemSchemas) {
		return new VisibleSchemas(grants, partialRevokes).isEverySchema(systemSchemas);
	}

	private static <T> CatalogRead<T> read(final Statement statement, final List<T> states,
			final List<String> sources) throws SQLException {
		final List<String> grants = strings(statement, "SHOW GRANTS");
		final VisibleSchemas visible = new VisibleSchemas(grants,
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

	private static String variable(final Statement statement, final String scope, final String name)
			throws SQLException {
		try (ResultSet rs = statement
				.executeQuery("SHOW " + scope + " VARIABLES WHERE Variable_name = '" + name + "'")) {
			return rs.next() ? rs.getString(2) : null;
		}
	}

	static final class VisibleSchemas {
		private final boolean wildcards;
		private boolean global;
		private final List<String> granted = new ArrayList<>();
		private final Set<String> revoked = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

		VisibleSchemas(final Collection<String> grants, final boolean partialRevokes) {
			wildcards = !partialRevokes;
			for (final String grant : grants) {
				final Matcher matcher = GRANT.matcher(grant);
				if (!matcher.matches() || !includesSelect(matcher.group(2))) {
					continue;
				}
				final String quote = matcher.group(4);
				final String schema = quote == null ? null : matcher.group(5).replace(quote + quote, quote);
				if ("REVOKE".equals(matcher.group(1))) {
					revoked.add(schema);
				} else if (schema == null) {
					global = true;
				} else {
					granted.add(schema);
				}
			}
		}

		private static boolean includesSelect(final String privileges) {
			final List<String> names = List.of(privileges.split(", "));
			return names.contains("SELECT") || names.contains("ALL PRIVILEGES");
		}

		boolean isEverySchema(final Set<String> systemSchemas) {
			return global && revoked.stream().allMatch(s -> systemSchemas.contains(s.toLowerCase(Locale.ROOT)));
		}

		boolean includes(final String schema) {
			return global && !revoked.contains(schema) || granted.stream().anyMatch(pattern -> matches(pattern, schema));
		}

		private boolean matches(final String pattern, final String schema) {
			if (!wildcards) {
				return pattern.equalsIgnoreCase(schema);
			}
			final StringBuilder regex = new StringBuilder();
			for (int i = 0; i < pattern.length(); i++) {
				final char c = pattern.charAt(i);
				if (c == '\\' && i + 1 < pattern.length()) {
					regex.append(Pattern.quote(String.valueOf(pattern.charAt(++i))));
				} else {
					regex.append(c == '%' ? ".*" : c == '_' ? "." : Pattern.quote(String.valueOf(c)));
				}
			}
			return Pattern.compile(regex.toString(), Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(schema)
					.matches();
		}
	}
}
