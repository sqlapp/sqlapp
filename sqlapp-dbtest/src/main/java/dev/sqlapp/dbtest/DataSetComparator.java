/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.dbtest.TableRows.DataRow;

/** Compares the rows of a data set with the database and describes the differences. */
final class DataSetComparator {
	private static final int MAX_LINES_PER_TABLE = 50;
	private static final int MAX_VALUE_LENGTH = 200;

	private final Connection connection;
	private final Dialect dialect;

	DataSetComparator(final Connection connection, final Dialect dialect) {
		this.connection = connection;
		this.dialect = dialect;
	}

	/** An expected row in comparable form, with exactly the columns of the file. */
	private record Expected(DataRow source, Map<String, Object> values) {
	}

	/** Returns an empty text when all tables match. */
	String compare(final List<TableRows> tables) throws SQLException {
		final StringBuilder report = new StringBuilder();
		for (final TableRows rows : tables) {
			new TableComparison(rows).compare(report);
		}
		return report.toString().stripTrailing();
	}

	private final class TableComparison {
		private final Table table;
		private final List<DataRow> source;
		private final Map<String, ColumnValues> columns = new LinkedHashMap<>();
		private final List<String> key = new ArrayList<>();

		TableComparison(final TableRows rows) {
			this.table = rows.table();
			this.source = rows.rows();
			final UniqueConstraint primaryKey = table.getConstraints().getPrimaryKeyConstraint();
			if (primaryKey != null) {
				primaryKey.getColumns().forEach(column -> key.add(column.getName()));
			}
			final Set<String> names = new LinkedHashSet<>(key);
			source.forEach(row -> names.addAll(row.values().keySet()));
			if (names.isEmpty()) {
				// Without a key, show a row by all its columns.
				table.getColumns().forEach(column -> names.add(column.getName()));
			}
			for (final Column column : table.getColumns()) {
				if (names.contains(column.getName())) {
					columns.put(column.getName(), new ColumnValues(dialect, column));
				}
			}
		}

		void compare(final StringBuilder report) throws SQLException {
			final List<Expected> expected = new ArrayList<>();
			for (final DataRow row : source) {
				expected.add(expected(row));
			}
			final List<Map<String, Object>> actual = read();
			final boolean keyed = !key.isEmpty() && !expected.isEmpty() && expected.stream()
					.allMatch(row -> key.stream().allMatch(name -> row.values().get(name) != null));
			final int[] match = keyed ? matchByKey(expected, actual) : matchAnyOrder(expected, actual);
			describe(expected, actual, match, report);
		}

		private Expected expected(final DataRow row) {
			final Map<String, Object> values = new LinkedHashMap<>();
			row.values().forEach((name, value) -> {
				try {
					values.put(name, columns.get(name).expected(value));
				} catch (final RuntimeException e) {
					throw new DataSetException("The column cannot hold the expected value " + row.location() + "." + name
							+ " = " + value + ": " + e.getMessage(), e);
				}
			});
			return new Expected(row, values);
		}

		private List<Map<String, Object>> read() throws SQLException {
			final var sql = dialect.createSqlBuilder();
			sql._add("SELECT ");
			String separator = "";
			for (final String name : columns.keySet()) {
				sql._add(separator).name(table.getColumns().get(name));
				separator = ", ";
			}
			sql._add(" FROM ").name(table, true);
			final List<Map<String, Object>> rows = new ArrayList<>();
			try (Statement statement = connection.createStatement();
					ResultSet result = statement.executeQuery(sql.toString())) {
				while (result.next()) {
					final Map<String, Object> row = new HashMap<>();
					int index = 0;
					for (final Map.Entry<String, ColumnValues> column : columns.entrySet()) {
						row.put(column.getKey(), column.getValue().read(result, ++index));
					}
					rows.add(row);
				}
			}
			return rows;
		}

		private Object actual(final Map<String, Object> row, final String name, final Object expected) {
			return columns.get(name).actual(row.get(name), expected);
		}

		private List<Object> key(final Map<String, Object> values) {
			return Arrays.asList(key.stream().map(values::get).toArray());
		}

		private int[] matchByKey(final List<Expected> expected, final List<Map<String, Object>> actual) {
			final Map<List<Object>, Integer> positions = new HashMap<>();
			for (int i = 0; i < actual.size(); i++) {
				final Map<String, Object> row = actual.get(i);
				positions.put(Arrays.asList(key.stream().map(name -> actual(row, name, null)).toArray()), i);
			}
			final Map<List<Object>, DataRow> seen = new HashMap<>();
			final int[] match = new int[expected.size()];
			for (int i = 0; i < match.length; i++) {
				final List<Object> value = key(expected.get(i).values());
				final DataRow previous = seen.put(value, expected.get(i).source());
				if (previous != null) {
					throw new DataSetException(expected.get(i).source().location() + " has the same primary key as "
							+ previous.location());
				}
				match[i] = positions.getOrDefault(value, -1);
			}
			return match;
		}

		private boolean matches(final Expected expected, final Map<String, Object> actual) {
			return expected.values().entrySet().stream().allMatch(
					entry -> Objects.equals(entry.getValue(), actual(actual, entry.getKey(), entry.getValue())));
		}

		/** Gives each expected row a different equal row; the rest gets the most similar one. */
		private int[] matchAnyOrder(final List<Expected> expected, final List<Map<String, Object>> actual) {
			final int[] match = new int[expected.size()];
			Arrays.fill(match, -1);
			final int[] owner = new int[actual.size()];
			Arrays.fill(owner, -1);
			final List<List<Integer>> candidates = new ArrayList<>();
			for (final Expected row : expected) {
				final List<Integer> equal = new ArrayList<>();
				for (int i = 0; i < actual.size(); i++) {
					if (matches(row, actual.get(i))) {
						equal.add(i);
					}
				}
				candidates.add(equal);
			}
			for (int i = 0; i < match.length; i++) {
				augment(i, candidates, match, owner);
			}
			for (int i = 0; i < match.length; i++) {
				if (match[i] < 0) {
					int best = -1;
					int fewest = Integer.MAX_VALUE;
					for (int j = 0; j < owner.length; j++) {
						final int differences = owner[j] >= 0 ? Integer.MAX_VALUE
								: differences(expected.get(i), actual.get(j)).size();
						// Rows without any common value are not worth pairing.
						if (differences < fewest && differences < expected.get(i).values().size()) {
							best = j;
							fewest = differences;
						}
					}
					if (best >= 0) {
						match[i] = best;
						owner[best] = i;
					}
				}
			}
			return match;
		}

		/** Finds a free row for an expected one, moving earlier choices where necessary. */
		private static void augment(final int start, final List<List<Integer>> candidates, final int[] match,
				final int[] owner) {
			final int[] from = new int[owner.length];
			Arrays.fill(from, -1);
			final Deque<Integer> queue = new ArrayDeque<>(List.of(start));
			while (!queue.isEmpty()) {
				final int row = queue.remove();
				for (final int candidate : candidates.get(row)) {
					if (from[candidate] >= 0) {
						continue;
					}
					from[candidate] = row;
					if (owner[candidate] >= 0) {
						queue.add(owner[candidate]);
						continue;
					}
					int current = candidate;
					while (current >= 0) {
						final int taker = from[current];
						final int previous = match[taker];
						match[taker] = current;
						owner[current] = taker;
						current = previous;
					}
					return;
				}
			}
		}

		private List<String> differences(final Expected expected, final Map<String, Object> actual) {
			final List<String> lines = new ArrayList<>();
			expected.values().forEach((name, value) -> {
				final Object found = actual(actual, name, value);
				if (!Objects.equals(value, found)) {
					lines.add(name + ": expected " + show(value) + " but was " + show(found));
				}
			});
			return lines;
		}

		private void describe(final List<Expected> expected, final List<Map<String, Object>> actual, final int[] match,
				final StringBuilder report) {
			final List<String> lines = new ArrayList<>();
			final boolean[] used = new boolean[actual.size()];
			int different = 0;
			int missing = 0;
			for (int i = 0; i < match.length; i++) {
				final Expected row = expected.get(i);
				if (match[i] < 0) {
					missing++;
					lines.add(identify(row.values()) + "  missing (" + row.source().location() + ")");
					continue;
				}
				used[match[i]] = true;
				final List<String> differences = differences(row, actual.get(match[i]));
				if (!differences.isEmpty()) {
					different++;
					final Map<String, Object> found = comparable(actual.get(match[i]));
					differences.forEach(line -> lines.add(identify(key.isEmpty() ? row.values() : found) + "  " + line));
				}
			}
			int unexpected = 0;
			for (int i = 0; i < used.length; i++) {
				if (!used[i]) {
					unexpected++;
					lines.add(identify(comparable(actual.get(i))) + "  unexpected");
				}
			}
			if (lines.isEmpty()) {
				return;
			}
			final List<String> summary = new ArrayList<>();
			count(summary, different, "differs", "differ");
			count(summary, missing, "is missing", "are missing");
			count(summary, unexpected, "is unexpected", "are unexpected");
			report.append(TableRows.displayName(table)).append(": ").append(String.join(", ", summary)).append('\n');
			lines.stream().limit(MAX_LINES_PER_TABLE).forEach(line -> report.append("  ").append(line).append('\n'));
			if (lines.size() > MAX_LINES_PER_TABLE) {
				report.append("  and ").append(lines.size() - MAX_LINES_PER_TABLE).append(" more\n");
			}
		}

		private static void count(final List<String> summary, final int rows, final String one, final String many) {
			if (rows > 0) {
				summary.add(rows + (rows == 1 ? " row " + one : " rows " + many));
			}
		}

		private Map<String, Object> comparable(final Map<String, Object> actual) {
			final Map<String, Object> values = new LinkedHashMap<>();
			columns.keySet().forEach(name -> values.put(name, actual(actual, name, null)));
			return values;
		}

		/** The primary key where it is known, otherwise all values. */
		private String identify(final Map<String, Object> values) {
			final boolean keyed = !key.isEmpty() && key.stream().allMatch(name -> values.get(name) != null);
			final List<String> parts = new ArrayList<>();
			for (final String name : keyed ? key : List.copyOf(values.keySet())) {
				parts.add(name + "=" + show(values.get(name)));
			}
			return parts.isEmpty() ? "any row" : String.join(", ", parts);
		}
	}

	private static String show(final Object value) {
		String text = value instanceof final java.math.BigDecimal number ? number.toPlainString() : String.valueOf(value);
		if (text.length() > MAX_VALUE_LENGTH) {
			text = text.substring(0, MAX_VALUE_LENGTH) + "...";
		}
		return value instanceof String ? "\"" + text + "\"" : text;
	}
}
