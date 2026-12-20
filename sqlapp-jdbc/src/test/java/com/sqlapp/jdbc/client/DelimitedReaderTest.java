/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DelimitedReaderTest {

	@TempDir
	Path directory;

	private List<ImportReader.Line> read(final ImportFormat format, final String text) throws IOException {
		final Path path = Files.writeString(directory.resolve("data"), text);
		final List<ImportReader.Line> lines = new ArrayList<>();
		try (ImportReader reader = new DelimitedReader(path, StandardCharsets.UTF_8, format)) {
			for (ImportReader.Line line = reader.read(); line != null; line = reader.read()) {
				lines.add(line);
			}
		}
		return lines;
	}

	private static ImportReader.Line line(final long number, final Object... values) {
		return new ImportReader.Line(number, Arrays.asList(values));
	}

	@Test
	void csvValuesAndMixedLineBreaks() throws Exception {
		assertEquals(
				List.of(line(1, "a", null, ""), line(2, "x \"y\"", " z ", "1,\r\n2"), line(4, "#", "q\"r", null),
						line(5, (Object) null), line(6, "last")),
				read(ImportFormat.CSV, "a,,\"\"\r\n\"x \"\"y\"\"\", z ,\"1,\r\n2\"\n#,q\"r,\r\n\r\nlast"));
	}

	private void malformed(final long line, final ImportFormat format, final String text) {
		assertEquals(line, assertThrows(ImportReader.MalformedException.class, () -> read(format, text), text).line(),
				text);
	}

	@Test
	void damagedCsvStops() {
		malformed(2, ImportFormat.CSV, "a,b\n1,\"open\n2,x\n");
		malformed(1, ImportFormat.CSV, "\"a\"b,c\n");
		malformed(4, ImportFormat.CSV, "a,b\n\"1\n1\",2\n3,\"4\"x\n");
		// Old Mac line breaks
		malformed(1, ImportFormat.CSV, "a,b\r1,2\r");
		malformed(1, ImportFormat.CSV, "\"a\",\"b\"\r\"1\",\"2\"\r");
	}

	/**
	 * A known limit: the text after the missing quote happens to end with a quote.
	 */
	@Test
	void anUnclosedQuoteBeforeAFinalQuoteIsNotSeen() throws Exception {
		assertEquals(List.of(line(1, "a", "b")), read(ImportFormat.CSV, "a,\"b\"\""));
	}

	@Test
	void ends() throws Exception {
		for (final ImportFormat format : List.of(ImportFormat.CSV, ImportFormat.TSV)) {
			final String d = String.valueOf(format.delimiter());
			assertEquals(List.of(), read(format, ""));
			assertEquals(List.of(line(1, "a", null)), read(format, "a" + d));
			assertEquals(List.of(line(1, "a", null)), read(format, "a" + d + "\r\n"));
			assertEquals(List.of(line(1, "a", "b")), read(format, "a" + d + "b"));
			assertEquals(List.of(line(1, "a"), line(2, (Object) null)), read(format, "a\n\n"));
			assertEquals(List.of(line(1, "a")), read(format, "\uFEFFa"));
		}
	}

	/** The decoder delivers 8 Ki characters, the parser keeps 1 Mi. */
	@Test
	void tokensAcrossTheBuffers() throws Exception {
		for (final int size : new int[] { 8192, 1024 * 1024 }) {
			for (int length = size - 9; length <= size + 1; length++) {
				final String pad = "x".repeat(length);
				assertEquals(List.of(line(1, pad, "q\"r\r\n", null), line(3, "", "z")),
						read(ImportFormat.CSV, pad + ",\"q\"\"r\r\n\",\r\n\"\",z\r\n"));
				assertEquals(List.of(line(1, pad, "\t\\\r\n"), line(2, "b"), line(3, "c")),
						read(ImportFormat.TSV, pad + "\t\\t\\\\\\r\\n\r\nb\rc"));
			}
		}
	}

	@Test
	void longValues() throws Exception {
		final String value = "v".repeat(DelimitedReader.MAX_FIELD_LENGTH - 2);
		assertEquals(List.of(line(1, value, "b")), read(ImportFormat.TSV, value + "\tb\n"));
		assertEquals(List.of(line(1, value, "b")), read(ImportFormat.CSV, "\"" + value + "\",b\n"));
		malformed(2, ImportFormat.TSV, "a\n" + value + "vvvvv\n");
		malformed(2, ImportFormat.CSV, "a\n\"" + value + "vvvvv\n");
	}

	@Test
	void bytesThatAreNoText() throws Exception {
		final byte[] text = ("a\n" + "line\n".repeat(500_000)).getBytes(StandardCharsets.UTF_8);
		text[text.length - 3] = (byte) 0xFF;
		final Path path = Files.write(directory.resolve("bytes"), text);
		for (final ImportFormat format : List.of(ImportFormat.CSV, ImportFormat.TSV)) {
			try (ImportReader reader = new DelimitedReader(path, StandardCharsets.UTF_8, format)) {
				final var e = assertThrows(ImportReader.MalformedException.class, () -> {
					while (reader.read() != null) {
						// to the damaged line
					}
				});
				// Read ahead, so the line is a lower bound.
				org.junit.jupiter.api.Assertions.assertTrue(e.line() > 1 && e.line() <= 500_001, () -> "" + e.line());
				assertThrows(IllegalStateException.class, reader::fingerprint);
			}
		}
	}

	/**
	 * Files written by the writers of sqlapp-core are read with the same values.
	 */
	@Test
	void readsWhatSqlappWrites() throws Exception {
		final String[][] rows = { { "h1", "h2", "h3" }, { " a ", "q\"r,\t", "x\r\ny\nz" }, { "#1", "C:\\temp", null },
				{ null, "\\", "end\\" }, { "\"q\"", "\u65E5\u672C\u8A9E", " " } };
		final List<ImportReader.Line> expected = new ArrayList<>();
		for (final String[] row : rows) {
			expected.add(line(0, (Object[]) row));
		}
		for (final boolean quoteAll : new boolean[] { false, true }) {
			final var text = new java.io.StringWriter();
			try (var writer = new com.sqlapp.util.file.CsvWriter(text, settings -> {
				keep(settings);
				settings.setQuoteAllFields(quoteAll);
				settings.setQuoteNulls(false);
				settings.setNormalizeLineEndingsWithinQuotes(false);
			})) {
				for (final String[] row : rows) {
					writer.writeRow(row);
				}
			}
			assertEquals(expected, withoutNumbers(read(ImportFormat.CSV, text.toString())));
		}
		final var text = new java.io.StringWriter();
		try (var writer = new com.sqlapp.util.file.TsvWriter(text, DelimitedReaderTest::keep)) {
			for (final String[] row : rows) {
				writer.writeRow(row);
			}
		}
		assertEquals(expected, withoutNumbers(read(ImportFormat.TSV, text.toString())));
	}

	private static void keep(final com.univocity.parsers.common.CommonWriterSettings<?> settings) {
		settings.setIgnoreLeadingWhitespaces(false);
		settings.setIgnoreTrailingWhitespaces(false);
		settings.getFormat().setLineSeparator("\n");
	}

	private static List<ImportReader.Line> withoutNumbers(final List<ImportReader.Line> lines) {
		return lines.stream().map(line -> new ImportReader.Line(0, line.values())).toList();
	}

	@Test
	void tsvEscapes() throws Exception {
		assertEquals(List.of(line(1, "a\tb", "C:\\x", "\\", "\"q\"", "end\\")),
				read(ImportFormat.TSV, "a\\tb\tC:\\x\t\\\\\t\"q\"\tend\\"));
	}
}
