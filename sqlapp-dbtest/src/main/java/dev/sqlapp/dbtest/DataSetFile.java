/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * The content of one file, before it is matched with the database.
 *
 * @param name   the name as given
 * @param tables rows by table name. A row holds exactly the keys of the file, so an
 *               absent key and an explicit null stay different
 */
record DataSetFile(String name, Map<String, List<Map<String, Object>>> tables) {

	static List<DataSetFile> read(final Class<?> base, final Supplier<Clock> clocks, final String... names) {
		Objects.requireNonNull(names, "files");
		if (names.length == 0) {
			throw new DataSetException("No data set file is given");
		}
		final Expressions expressions = new Expressions(clocks);
		final List<DataSetFile> files = new ArrayList<>();
		for (final String name : names) {
			files.add(read(base, expressions, name));
		}
		return files;
	}

	private static DataSetFile read(final Class<?> base, final Expressions expressions, final String name) {
		final DataSetFormat format = DataSetFormat.of(name);
		final URL url = find(base, name);
		final Object root;
		try (InputStream in = url.openStream()) {
			root = format.read(name, in);
		} catch (final IOException | RuntimeException e) {
			throw new DataSetException("Cannot read data set " + name + ": " + e.getMessage(), e);
		}
		if (!(root instanceof final Map<?, ?> tables) || tables.isEmpty()) {
			throw new DataSetException("Data set " + name + " must map table names to lists of rows");
		}
		final File directory = directory(url);
		final Map<String, List<Map<String, Object>>> result = new LinkedHashMap<>();
		tables.forEach((table, rows) -> result.put(String.valueOf(table),
				rows(name, String.valueOf(table), rows, expressions, directory)));
		return new DataSetFile(name, result);
	}

	private static List<Map<String, Object>> rows(final String file, final String table, final Object value,
			final Expressions expressions, final File directory) {
		if (!(value instanceof final List<?> list)) {
			throw new DataSetException("Table " + table + " in " + file
					+ " must be a list of rows; write [] for a table without rows");
		}
		final List<Map<String, Object>> rows = new ArrayList<>();
		for (int i = 0; i < list.size(); i++) {
			final String location = location(file, table, i);
			if (!(list.get(i) instanceof final Map<?, ?> source)) {
				throw new DataSetException(location + " must map column names to values");
			}
			final Map<String, Object> row = new LinkedHashMap<>();
			for (final Map.Entry<?, ?> entry : source.entrySet()) {
				final String column = String.valueOf(entry.getKey());
				try {
					row.put(column, expressions.evaluate(entry.getValue(), directory));
				} catch (final IOException | RuntimeException e) {
					throw new DataSetException(
							"Cannot evaluate " + location + "." + column + ": " + entry.getValue() + ": " + e.getMessage(),
							e);
				}
			}
			rows.add(row);
		}
		return rows;
	}

	static String location(final String file, final String table, final int index) {
		return file + ": " + table + "[" + index + "]";
	}

	private static URL find(final Class<?> base, final String name) {
		URL url = base == null ? null : base.getResource(name);
		if (url == null) {
			final String path = name.startsWith("/") ? name.substring(1) : name;
			ClassLoader loader = Thread.currentThread().getContextClassLoader();
			if (loader == null) {
				loader = DataSetFile.class.getClassLoader();
			}
			url = loader.getResource(path);
			if (url == null && base != null && base.getClassLoader() != null) {
				url = base.getClassLoader().getResource(path);
			}
		}
		if (url == null) {
			throw new DataSetException("Data set " + name + " is not on the classpath"
					+ (base == null ? "" : ", neither next to " + base.getName() + " nor at the root"));
		}
		return url;
	}

	private static File directory(final URL url) {
		if (!"file".equals(url.getProtocol())) {
			return null;
		}
		try {
			return new File(url.toURI()).getParentFile();
		} catch (final URISyntaxException e) {
			return null;
		}
	}
}
