/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * The rows of one table from all files.
 *
 * @param table the table in the database
 * @param rows  the rows in file order
 */
record TableRows(Table table, List<DataRow> rows) {

	/**
	 * @param location where the row stands, for messages
	 * @param values   values by column name; exactly the columns that the file names
	 */
	record DataRow(String location, Map<String, Object> values) {
	}

	static String displayName(final Table table) {
		return table.getSchemaName() == null ? table.getName() : table.getSchemaName() + "." + table.getName();
	}

	/** The database gives the value; an INSERT cannot name the column. */
	static boolean isComputed(final Column column) {
		return column.isHidden() || column.getFormula() != null && !column.getFormula().isEmpty();
	}

	static List<String> primaryKey(final Table table) {
		final UniqueConstraint primaryKey = table.getConstraints().getPrimaryKeyConstraint();
		return primaryKey == null ? List.of() : primaryKey.getColumns().stream().map(column -> column.getName()).toList();
	}

	/** Reads the given columns of all rows, as {@link ColumnValues#read} returns them. */
	static List<Map<String, Object>> read(final Connection connection, final Dialect dialect, final Table table,
			final Map<String, ColumnValues> columns, final boolean ordered) throws SQLException {
		final var sql = dialect.createSqlBuilder();
		sql._add("SELECT ");
		String separator = "";
		for (final String name : columns.keySet()) {
			sql._add(separator).name(table.getColumns().get(name));
			separator = ", ";
		}
		sql._add(" FROM ").name(table, true);
		if (ordered) {
			separator = " ORDER BY ";
			for (final String name : primaryKey(table)) {
				sql._add(separator).name(table.getColumns().get(name));
				separator = ", ";
			}
		}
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

	static List<TableRows> resolve(final List<DataSetFile> files, final MetadataCache metadata,
			final Connection connection, final Dialect dialect) throws SQLException {
		final Set<String> names = new LinkedHashSet<>();
		files.forEach(file -> names.addAll(file.tables().keySet()));
		final Map<String, Table> tables = metadata.resolve(connection, dialect, names);
		final Map<Table, TableRows> result = new IdentityHashMap<>();
		final List<TableRows> ordered = new ArrayList<>();
		for (final DataSetFile file : files) {
			final Map<Table, String> seen = new IdentityHashMap<>();
			file.tables().forEach((name, rows) -> {
				final Table table = tables.get(name);
				final String previous = seen.put(table, name);
				if (previous != null) {
					throw new DataSetException(file.name() + " names the table " + displayName(table) + " twice: "
							+ previous + ", " + name);
				}
				final TableRows target = result.computeIfAbsent(table, key -> {
					final TableRows created = new TableRows(key, new ArrayList<>());
					ordered.add(created);
					return created;
				});
				final Map<String, Column> columns = new HashMap<>();
				for (int i = 0; i < rows.size(); i++) {
					target.rows().add(row(table, DataSetFile.location(file.name(), name, i), rows.get(i), columns));
				}
			});
		}
		return ordered;
	}

	private static DataRow row(final Table table, final String location, final Map<String, Object> source,
			final Map<String, Column> columns) {
		final Map<String, Object> values = new LinkedHashMap<>();
		source.forEach((name, value) -> {
			final Column column = columns.computeIfAbsent(name, key -> column(table, location, key));
			if (values.containsKey(column.getName())) {
				throw new DataSetException(location + " names the column " + column.getName() + " twice");
			}
			values.put(column.getName(), value);
		});
		return new DataRow(location, values);
	}

	private static Column column(final Table table, final String location, final String name) {
		final List<Column> columns = new ArrayList<>(table.getColumns());
		List<Column> matches = columns.stream().filter(column -> column.getName().equals(name)).toList();
		if (matches.isEmpty()) {
			matches = columns.stream().filter(column -> column.getName().equalsIgnoreCase(name)).toList();
		}
		if (matches.size() != 1) {
			throw new DataSetException(location + ": column " + name + (matches.isEmpty() ? " does not exist in "
					: " is ambiguous in ") + displayName(table) + ". Columns: "
					+ String.join(", ", columns.stream().map(Column::getName).toList()));
		}
		return matches.getFirst();
	}
}
