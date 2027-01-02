/**
 * Copyright (C) 2027-2027 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-testdata.
 *
 * sqlapp-testdata is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-testdata is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-testdata.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.testdata;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;

/**
 * Reads the tab-separated data files of this module. Lines that start with
 * {@code #} are comments.
 */
final class TsvResource {
	private TsvResource() {
	}

	static List<String[]> read(final String path) {
		try (InputStream in = TsvResource.class.getResourceAsStream(path)) {
			if (in == null) {
				throw new IllegalStateException("Missing test data resource: " + path);
			}
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
				// Regions and cities repeat in many rows; share them to save memory.
				final Map<String, String> texts = new HashMap<>();
				return reader.lines().filter(line -> !line.isBlank() && !line.startsWith("#")).map(line -> {
					final String[] row = line.split("\t", -1);
					for (int i = 0; i < row.length; i++) {
						final String shared = texts.putIfAbsent(row[i], row[i]);
						row[i] = shared == null ? row[i] : shared;
					}
					return row;
				}).toList();
			}
		} catch (IOException e) {
			throw new UncheckedIOException("Failed to read test data resource: " + path, e);
		}
	}

	/**
	 * Reads the second column of the rows whose first column is {@code key}. A text
	 * appears as often as the weight in the optional third column says.
	 */
	static List<String> read(final String path, final String key) {
		return read(path).stream().filter(row -> row[0].equals(key))
				.flatMap(row -> Collections.nCopies(row.length > 2 ? Integer.parseInt(row[2]) : 1, row[1]).stream())
				.toList();
	}

	/** Repeats each row as often as the weight in its last column says. */
	static List<String[]> weighted(final List<String[]> rows) {
		return rows.stream()
				.flatMap(row -> Collections.nCopies(Integer.parseInt(row[row.length - 1]), row).stream()).toList();
	}

	/** Reads one column of a row. */
	static Function<String[], String> column(final int index) {
		return row -> row[index];
	}

	static <T> T pick(final List<T> list, final Random random) {
		return list.get(random.nextInt(list.size()));
	}
}
