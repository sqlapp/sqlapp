/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Table;

/** Writes the rows of tables in the form that {@link DataSetFile} reads. */
final class DataSetWriter {

	private final Connection connection;
	private final Dialect dialect;

	DataSetWriter(final Connection connection, final Dialect dialect) {
		this.connection = connection;
		this.dialect = dialect;
	}

	static DataSetFormat format(final Path file, final List<String> tables) {
		final String name = file.getFileName().toString();
		final DataSetFormat format = DataSetFormat.of(name);
		if (tables.isEmpty()) {
			throw new DataSetException("No table is given for " + name);
		}
		if (format == DataSetFormat.CSV
				&& (tables.size() > 1 || !DataSetFormat.tableName(name).equalsIgnoreCase(tables.getFirst()))) {
			throw new DataSetException("A CSV file holds one table and has its name, such as " + tables.getFirst()
					+ ".csv, not " + name + " for " + String.join(", ", tables));
		}
		return format;
	}

	/** An existing file is replaced only after everything was read. */
	void write(final Path file, final DataSetFormat format, final Map<String, Table> tables) throws SQLException {
		final Map<String, DataSetFormat.Content> contents = new LinkedHashMap<>();
		for (final Map.Entry<String, Table> table : tables.entrySet()) {
			contents.put(table.getKey(), content(table.getValue()));
		}
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		try {
			format.write(out, contents);
			if (file.getParent() != null) {
				Files.createDirectories(file.getParent());
			}
			Files.write(file, out.toByteArray());
		} catch (final IOException | RuntimeException e) {
			throw new DataSetException("Cannot write " + file + ": " + e.getMessage(), e);
		}
	}

	private DataSetFormat.Content content(final Table table) throws SQLException {
		final Map<String, ColumnValues> columns = new LinkedHashMap<>();
		// Computed columns could not be loaded again.
		table.getColumns().stream().filter(column -> !TableRows.isComputed(column))
				.forEach(column -> columns.put(column.getName(), new ColumnValues(dialect, column)));
		final List<Map<String, Object>> rows = new ArrayList<>();
		for (final Map<String, Object> source : TableRows.read(connection, dialect, table, columns, true)) {
			final Map<String, Object> row = new LinkedHashMap<>();
			columns.forEach((name, values) -> {
				try {
					row.put(name, values.toFile(source.get(name)));
				} catch (final RuntimeException e) {
					throw new DataSetException("Cannot write " + TableRows.displayName(table) + "." + name + " = "
							+ source.get(name) + ": " + e.getMessage(), e);
				}
			});
			rows.add(row);
		}
		return new DataSetFormat.Content(List.copyOf(columns.keySet()), rows);
	}
}
