/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.schemas.rowiterator.DataFormat;
import dev.sqlapp.data.schemas.rowiterator.WorkbookSheets;
import dev.sqlapp.util.file.CsvParser;
import dev.sqlapp.util.file.CsvWriter;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;
import tools.jackson.dataformat.yaml.YAMLWriteFeature;

/** The file types of a data set. Reading gives table names with lists of rows, without evaluating expressions. */
enum DataSetFormat {
	YAML(".yml", ".yaml") {
		@Override
		Object read(final String name, final InputStream in) {
			return YAML_MAPPER.readValue(in, Object.class);
		}

		@Override
		void write(final OutputStream out, final Map<String, Content> tables) {
			YAML_MAPPER.writeValue(out, nested(tables));
		}
	},
	JSON(".json") {
		@Override
		Object read(final String name, final InputStream in) {
			return JSON_MAPPER.readValue(in, Object.class);
		}

		@Override
		void write(final OutputStream out, final Map<String, Content> tables) {
			JSON_MAPPER.writeValue(out, nested(tables));
		}
	},
	/** One table, which has the name of the file. */
	CSV(".csv") {
		@Override
		Object read(final String name, final InputStream in) throws IOException {
			final List<List<Object>> lines = new ArrayList<>();
			try (CsvParser parser = new CsvParser(in, StandardCharsets.UTF_8, settings -> {
				settings.setMaxCharsPerColumn(-1);
				settings.setMaxColumns(10_000);
				settings.setCommentProcessing(false);
				settings.setIgnoreLeadingWhitespaces(false);
				settings.setIgnoreTrailingWhitespaces(false);
				settings.setNormalizeLineEndingsWithinQuotes(false);
			})) {
				for (String[] line = parser.read(); line != null; line = parser.read()) {
					lines.add(new ArrayList<>(java.util.Arrays.asList(line)));
					if (line.length != lines.getFirst().size()) {
						throw new IllegalArgumentException("record " + lines.size() + " has " + line.length
								+ " values, but the first line names " + lines.getFirst().size() + " columns");
					}
				}
			}
			return Map.of(tableName(name), rows(tableName(name), lines));
		}

		@Override
		void write(final OutputStream out, final Map<String, Content> tables) {
			final Content content = tables.values().iterator().next();
			// Like PostgreSQL: nothing is NULL and "" is an empty text.
			try (CsvWriter writer = new CsvWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), settings -> {
				settings.setEmptyValue("\"\"");
				settings.setLineSeparator("\n");
				settings.setNormalizeLineEndingsWithinQuotes(false);
				settings.setIgnoreLeadingWhitespaces(false);
				settings.setIgnoreTrailingWhitespaces(false);
			})) {
				for (final List<Object> line : flat(content)) {
					writer.writeRow(line.stream().map(value -> value == null ? null : text(value)).toArray(String[]::new));
				}
			}
		}
	},
	/** One sheet for each table, which has the name of the sheet. */
	EXCEL(".xlsx") {
		@Override
		Object read(final String name, final InputStream in) throws IOException {
			final Map<String, Object> tables = new LinkedHashMap<>();
			WorkbookSheets.read(in, DataFormat.EXCEL).forEach((sheet, lines) -> tables.put(sheet, rows(sheet, lines)));
			return tables;
		}

		@Override
		void write(final OutputStream out, final Map<String, Content> tables) throws IOException {
			final Map<String, List<List<Object>>> sheets = new LinkedHashMap<>();
			tables.forEach((name, content) -> {
				final List<List<Object>> lines = new ArrayList<>();
				for (final List<Object> line : flat(content)) {
					// An empty text would be an empty cell, which is NULL.
					lines.add(line.stream().map(value -> "".equals(value) ? "${''}" : cell(value))
							.collect(java.util.stream.Collectors.toCollection(ArrayList::new)));
				}
				sheets.put(name, lines);
			});
			WorkbookSheets.write(out, DataFormat.EXCEL, sheets);
		}
	};

	/**
	 * What is written for one table.
	 *
	 * @param columns all columns, also for a table without rows
	 * @param rows    values that {@link ColumnValues#toFile} returned
	 */
	record Content(List<String> columns, List<Map<String, Object>> rows) {
	}

	private static final ObjectMapper YAML_MAPPER = YAMLMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
			.disable(YAMLWriteFeature.WRITE_DOC_START_MARKER).disable(YAMLWriteFeature.SPLIT_LINES).build();

	private static final ObjectMapper JSON_MAPPER = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
			.enable(SerializationFeature.INDENT_OUTPUT).build();

	/** The digits that a cell holds exactly. */
	private static final int CELL_PRECISION = 15;

	private final List<String> extensions;

	DataSetFormat(final String... extensions) {
		this.extensions = List.of(extensions);
	}

	static DataSetFormat of(final String name) {
		final String lower = Objects.requireNonNull(name, "file").toLowerCase(Locale.ROOT);
		for (final DataSetFormat format : values()) {
			if (format.extensions.stream().anyMatch(lower::endsWith)) {
				return format;
			}
		}
		throw new DataSetException("Data set " + name + " must be a .yml, .yaml, .json, .csv or .xlsx file");
	}

	abstract Object read(String name, InputStream in) throws IOException;

	abstract void write(OutputStream out, Map<String, Content> tables) throws IOException;

	/** The table that a CSV file holds: {@code sales.orders} for {@code before/sales.orders.csv}. */
	static String tableName(final String name) {
		final String file = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
		return file.substring(0, file.lastIndexOf('.'));
	}

	/** The first line names the columns. */
	private static List<Map<String, Object>> rows(final String table, final List<List<Object>> lines) {
		final List<Map<String, Object>> rows = new ArrayList<>();
		if (lines.isEmpty()) {
			return rows;
		}
		final List<String> columns = lines.getFirst().stream()
				.map(name -> name == null ? "" : String.valueOf(name).strip()).toList();
		for (int i = 0; i < columns.size(); i++) {
			if (columns.get(i).isEmpty()) {
				throw new IllegalArgumentException("column " + (i + 1) + " of " + table + " has no name");
			}
			if (columns.indexOf(columns.get(i)) != i) {
				throw new IllegalArgumentException(table + " names the column " + columns.get(i) + " twice");
			}
		}
		for (final List<Object> line : lines.subList(1, lines.size())) {
			if (line.size() > columns.size()) {
				throw new IllegalArgumentException("row " + rows.size() + " of " + table + " has the value " + line.getLast()
						+ " in a column without a name");
			}
			final Map<String, Object> row = new LinkedHashMap<>();
			for (int i = 0; i < columns.size(); i++) {
				row.put(columns.get(i), i < line.size() ? line.get(i) : null);
			}
			rows.add(row);
		}
		return rows;
	}

	private static List<List<Object>> flat(final Content content) {
		final List<List<Object>> lines = new ArrayList<>();
		lines.add(new ArrayList<>(content.columns()));
		for (final Map<String, Object> row : content.rows()) {
			final List<Object> line = new ArrayList<>();
			content.columns().forEach(column -> line.add(flat(row.get(column))));
			if (line.stream().allMatch(Objects::isNull)) {
				// A line without any value would be skipped as an empty one.
				line.set(0, "${null}");
			}
			lines.add(line);
		}
		return lines;
	}

	private static Object flat(final Object value) {
		return value instanceof Map<?, ?> || value instanceof List<?> ? ColumnValues.jsonText(value) : value;
	}

	private static String text(final Object value) {
		return value instanceof final BigDecimal number ? number.toPlainString() : value.toString();
	}

	private static Object cell(final Object value) {
		return value instanceof final BigDecimal number && number.precision() > CELL_PRECISION ? text(number) : value;
	}

	private static Map<String, List<Map<String, Object>>> nested(final Map<String, Content> tables) {
		final Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
		tables.forEach((name, content) -> result.put(name, content.rows()));
		return result;
	}
}
