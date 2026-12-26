/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.util.file;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

class TextFileSettingsTest {

	@Test
	void csvDefaultsKeepSpacesAndTellEmptyFromNull() throws IOException {
		assertArrayEquals(new String[] { " a ", "", null, "#b" }, csv("\" a \",\"\",,#b\r\n", s -> {
		}).getFirst());
	}

	@Test
	void csvSettingsAreApplied() throws IOException {
		final List<String[]> rows = csv("a;\"\";\n\"x\ny\";b;c\n", s -> {
			s.setDelimiter(';');
			s.setLineSeparatorDetection(false);
			s.setLineSeparator("\n");
			s.setEmptyValue(null);
			s.setNullValue("NULL");
		});
		assertArrayEquals(new String[] { "a", null, "NULL" }, rows.get(0));
		assertArrayEquals(new String[] { "x\ny", "b", "c" }, rows.get(1));
	}

	@Test
	void keepQuotesKeepsTheQuotesOfAQuotedValue() throws IOException {
		assertArrayEquals(new String[] { "\"x\"", "y" }, csv("\"x\",y\n", s -> s.setKeepQuotes(true)).getFirst());
	}

	@Test
	void csvLimitsAreApplied() throws IOException {
		assertEquals(4096, csv("x".repeat(4096) + "\n", s -> {
		}).getFirst()[0].length());
		assertThrows(RuntimeException.class, () -> csv("x".repeat(4097) + "\n", s -> {
		}));
		assertEquals(512, csv(",".repeat(511) + "\n", s -> {
		}).getFirst().length);
		assertThrows(RuntimeException.class, () -> csv(",".repeat(512) + "\n", s -> {
		}));
		assertThrows(RuntimeException.class, () -> csv("abcdef\n", s -> s.setMaxCharsPerColumn(3)));
		assertThrows(RuntimeException.class, () -> csv("a,b,c\n", s -> s.setMaxColumns(2)));
	}

	@Test
	void unescapedQuoteInQuotedValueIsAnError() {
		assertThrows(RuntimeException.class, () -> csv("\"a\"b\",c\n", s -> {
		}));
	}

	@Test
	void csvWriterSettingsAreApplied() {
		final StringWriter text = new StringWriter();
		try (CsvWriter writer = new CsvWriter(text, s -> {
			s.setDelimiter('\t');
			s.setQuoteAllFields(true);
			s.setQuoteNulls(false);
			s.setNullValue("");
			s.setEmptyValue("E");
			s.setLineSeparator("\n");
		})) {
			writer.writeRow("a", null, "");
		}
		assertEquals("\"a\"\t\t\"E\"\n", text.toString());
	}

	@Test
	void writersDoNotLimitValues() {
		final String value = "x".repeat(10_000);
		final String[] row = new String[1000];
		java.util.Arrays.fill(row, "v");
		final StringWriter text = new StringWriter();
		try (CsvWriter writer = new CsvWriter(text, s -> s.setLineSeparator("\n"))) {
			writer.writeRow(value);
			writer.writeRow(row);
		}
		assertEquals(value + "\n" + String.join(",", row) + "\n", text.toString());
	}

	@Test
	void tsvRoundTripsEscapes() throws IOException {
		final StringWriter text = new StringWriter();
		try (TsvWriter writer = new TsvWriter(text, s -> s.setLineSeparator("\n"))) {
			writer.writeRow("a\tb", "c\nd", "e\\f");
		}
		assertEquals("a\\tb\tc\\nd\te\\\\f\n", text.toString());
		try (TsvParser parser = new TsvParser(new StringReader(text.toString()), s -> s.setLineSeparator("\n"))) {
			assertArrayEquals(new String[] { "a\tb", "c\nd", "e\\f" }, parser.read());
			assertNull(parser.read());
		}
	}

	@Test
	void fileTypeUsesItsDelimiter() throws IOException {
		final StringWriter text = new StringWriter();
		try (AbstractFileWriter writer = FileType.SSV.createWriter(text)) {
			writer.writeRow("a", "b");
		}
		try (AbstractFileParser parser = FileType.SSV.createParser(new StringReader(text.toString()))) {
			assertArrayEquals(new String[] { "a", "b" }, parser.read());
		}
	}

	private static List<String[]> csv(final String text, final Consumer<CsvParserSettings> settings)
			throws IOException {
		final List<String[]> rows = new ArrayList<>();
		try (CsvParser parser = new CsvParser(new StringReader(text), settings)) {
			parser.readAll((row, index) -> rows.add(row));
		}
		return rows;
	}
}
