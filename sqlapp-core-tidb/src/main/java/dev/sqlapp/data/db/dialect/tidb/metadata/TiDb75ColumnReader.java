/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlColumn800Reader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;

/**
 * Reads columns on TiDB 7.5, which reports an expression default such as
 * {@code DEFAULT (uuid())} without {@code DEFAULT_GENERATED} in
 * {@code COLUMNS.EXTRA}, exactly like the string literal {@code 'uuid()'}.
 * <p>
 * Exception to the batched metadata rule: only for a table with a default that
 * has the shape of a function call and no {@code DEFAULT_GENERATED}, this
 * reader runs {@code SHOW CREATE TABLE} once and takes the column as an
 * expression default when its definition has {@code DEFAULT (}. Tables
 * without such a default cost no additional statement.
 * </p>
 */
public class TiDb75ColumnReader extends MySqlColumn800Reader {
	private static final Pattern CALL = Pattern.compile("(?is)[a-z_][a-z0-9_]*\\s*\\(.*\\)");

	private record Ambiguous(Column column, String expression) {
	}

	private final Map<List<String>, List<Ambiguous>> ambiguous = new LinkedHashMap<>();

	/**
	 * Creates the reader.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDb75ColumnReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Column> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		ambiguous.clear();
		final List<Column> result = super.doGetAll(connection, context, productVersionInfo);
		if (ambiguous.isEmpty()) {
			return result;
		}
		try (var statement = connection.createStatement()) {
			for (final Map.Entry<List<String>, List<Ambiguous>> table : ambiguous.entrySet()) {
				final String ddl;
				try (var rows = statement.executeQuery(
						"SHOW CREATE TABLE " + quote(table.getKey().get(0)) + "." + quote(table.getKey().get(1)))) {
					if (!rows.next()) {
						throw new IllegalStateException("No SHOW CREATE TABLE result for " + table.getKey());
					}
					ddl = rows.getString(2);
				}
				for (final Ambiguous candidate : table.getValue()) {
					if (isExpressionDefault(ddl, candidate.column().getName())) {
						candidate.column().setDefaultValue("(" + candidate.expression() + ")");
					}
				}
			}
		} catch (final SQLException e) {
			throw new IllegalStateException("Failed to read TiDB 7.5 expression defaults with SHOW CREATE TABLE", e);
		} finally {
			ambiguous.clear();
		}
		return result;
	}

	@Override
	protected Column createColumn(final Connection connection, final ExResultSet rs) throws SQLException {
		final Column column = super.createColumn(connection, rs);
		final String def = getString(rs, "COLUMN_DEFAULT");
		final String extra = getString(rs, "EXTRA");
		if (def != null && CALL.matcher(def).matches()
				&& (extra == null || !extra.toUpperCase(java.util.Locale.ROOT).contains("DEFAULT_GENERATED"))
				&& !(column.getDataType() != null && column.getDataType().isDateTime()
						&& def.matches("(?i)current_timestamp(?:\\(\\d*\\))?"))) {
			ambiguous.computeIfAbsent(List.of(getString(rs, "TABLE_SCHEMA"), getString(rs, "TABLE_NAME")),
					k -> new ArrayList<>()).add(new Ambiguous(column, def));
		}
		return column;
	}

	/**
	 * Whether the column definition in {@code SHOW CREATE TABLE} has an
	 * expression default: its first {@code DEFAULT} outside a quoted string is
	 * followed by {@code (}.
	 */
	static boolean isExpressionDefault(final String ddl, final String columnName) {
		final String start = "  " + quote(columnName) + " ";
		for (final String line : ddl.split("\\R")) {
			if (!line.startsWith(start)) {
				continue;
			}
			char quote = 0;
			for (int i = start.length(); i < line.length(); i++) {
				final char c = line.charAt(i);
				if (quote != 0) {
					if (c == '\\') {
						i++;
					} else if (c == quote) {
						quote = 0;
					}
				} else if (c == '\'' || c == '"' || c == '`') {
					quote = c;
				} else if (line.startsWith(" DEFAULT ", i)) {
					return line.startsWith("(", i + " DEFAULT ".length());
				}
			}
			throw new IllegalStateException("No DEFAULT in the TiDB definition of column " + columnName + ": " + line);
		}
		throw new IllegalStateException("Column " + columnName + " not found in SHOW CREATE TABLE");
	}

	private static String quote(final String name) {
		return "`" + name.replace("`", "``") + "`";
	}
}
