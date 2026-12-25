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

package dev.sqlapp.jdbc.client;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import dev.sqlapp.util.file.AbstractFileParser;
import dev.sqlapp.util.file.CsvParser;
import dev.sqlapp.util.file.CsvParserSettings;
import dev.sqlapp.util.file.TextParserSettings;
import dev.sqlapp.util.file.TsvParser;

/**
 * Reads CSV and TSV with the sqlapp-core parsers, set up to keep every value as
 * it is in the file: spaces and lines starting with {@code #} are data.
 */
final class DelimitedReader implements ImportReader {

	/**
	 * Longest value, so that a missing quote does not read a large file into one.
	 */
	static final int MAX_FIELD_LENGTH = 16 * 1024 * 1024;

	private static final int MAX_COLUMNS = 4096;

	private final ImportFormat format;
	private final MessageDigest digest;
	private final AbstractFileParser parser;
	/** Line breaks before the next record. */
	private long lines;
	private boolean ended;

	DelimitedReader(final Path path, final Charset charset, final ImportFormat format) throws IOException {
		if (format != ImportFormat.CSV && format != ImportFormat.TSV) {
			throw new IllegalArgumentException("DelimitedReader requires CSV or TSV");
		}
		this.format = format;
		try {
			this.digest = MessageDigest.getInstance("SHA-256");
		} catch (final NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
		final Reader text = new InputStreamReader(new DigestInputStream(Files.newInputStream(path), digest),
				charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
						.onUnmappableCharacter(CodingErrorAction.REPORT));
		this.parser = format == ImportFormat.CSV ? new CsvParser(text, DelimitedReader::csv)
				: new TsvParser(new LineBreakReader(text), DelimitedReader::keepValues);
	}

	/** An unescaped quote in a quoted value is an error by default. */
	private static void csv(final CsvParserSettings settings) {
		keepValues(settings);
		settings.setIgnoreLeadingWhitespacesInQuotes(false);
		settings.setIgnoreTrailingWhitespacesInQuotes(false);
		settings.setNormalizeLineEndingsWithinQuotes(false);
		// The quotes tell a line break in a value from the CR of a CR LF, and "" from
		// an empty field.
		settings.setKeepQuotes(true);
		settings.setEmptyValue("\"\"");
	}

	private static void keepValues(final TextParserSettings settings) {
		settings.setIgnoreLeadingWhitespaces(false);
		settings.setIgnoreTrailingWhitespaces(false);
		settings.setSkipEmptyLines(false);
		settings.setCommentProcessing(false);
		settings.setMaxCharsPerColumn(MAX_FIELD_LENGTH);
		settings.setMaxColumns(MAX_COLUMNS);
		// Values can be personal data and do not belong in messages.
		settings.setErrorContentLength(0);
		// A detected separator would break files with mixed line breaks.
		settings.setLineSeparatorDetection(false);
		settings.setLineSeparator("\n");
	}

	@Override
	public Line read() throws IOException {
		final long start = lines + 1;
		final String[] texts;
		try {
			texts = ended ? null : parser.read();
		} catch (final RuntimeException e) {
			throw failure(e, start);
		}
		if (texts == null) {
			ended = true;
			return null;
		}
		lines++;
		final List<Object> values = new ArrayList<>(texts.length);
		for (int i = 0; i < texts.length; i++) {
			if (format == ImportFormat.CSV) {
				values.add(csvValue(texts[i], i == texts.length - 1, start));
			} else {
				values.add(texts[i]);
			}
		}
		return new Line(start, values);
	}

	/** The value without its quotes or the CR of the line break. */
	private String csvValue(final String text, final boolean last, final long line) throws MalformedException {
		if (text == null) {
			return null;
		}
		int end = text.length();
		if (text.charAt(0) == '"') {
			if (end == 1 || text.charAt(end - 1) != '"') {
				throw new MalformedException(line, "A quoted value of the record is not closed", null);
			}
			// The parser does not count these line breaks.
			for (int i = text.indexOf('\n'); i >= 0; i = text.indexOf('\n', i + 1)) {
				lines++;
			}
			return text.substring(1, end - 1);
		}
		if (last && text.charAt(end - 1) == '\r') {
			end--;
		}
		if (text.lastIndexOf('\r', end - 1) >= 0) {
			throw new MalformedException(line,
					"A CR without LF is outside of quotes; records must end with LF or CR LF", null);
		}
		return end == 0 ? null : text.substring(0, end);
	}

	private static IOException failure(final RuntimeException e, final long line) {
		for (Throwable cause = e; cause != null; cause = cause.getCause()) {
			if (cause instanceof CharacterCodingException) {
				return new MalformedException(line,
						"The file has bytes that are no text in the charset, at or after this line", e);
			}
			if (cause instanceof final IOException io) {
				return io;
			}
			if (cause instanceof ArrayIndexOutOfBoundsException) {
				return new MalformedException(line, "The record has a value longer than " + MAX_FIELD_LENGTH
						+ " characters or more than " + MAX_COLUMNS + " fields", e);
			}
		}
		return new MalformedException(line, "The quotes of the record are not valid", e);
	}

	@Override
	public String fingerprint() {
		if (!ended) {
			throw new IllegalStateException("The file was not read to its end");
		}
		try {
			return HexFormat.of().formatHex(((MessageDigest) digest.clone()).digest());
		} catch (final CloneNotSupportedException e) {
			throw new IllegalStateException(e);
		}
	}

	@Override
	public void close() throws IOException {
		try {
			parser.close();
		} catch (final IllegalStateException e) {
			if (e.getCause() instanceof final IOException io) {
				throw io;
			}
			throw e;
		}
	}

	/**
	 * Turns CR LF and CR into LF and ends the last record with one, because the
	 * parser loses a backslash at the end of the file. Only for TSV, where a line
	 * break in a value is written as an escape.
	 */
	private static final class LineBreakReader extends Reader {
		private final Reader source;
		private boolean afterCr;
		private boolean open;

		private LineBreakReader(final Reader source) {
			this.source = source;
		}

		@Override
		public int read(final char[] target, final int offset, final int length) throws IOException {
			if (length == 0) {
				return 0;
			}
			int written;
			do {
				final int count = source.read(target, offset, length);
				if (count < 0) {
					if (!open) {
						return count;
					}
					open = false;
					target[offset] = '\n';
					return 1;
				}
				written = 0;
				for (int i = offset; i < offset + count; i++) {
					final char c = target[i];
					if (c != '\n' || !afterCr) {
						target[offset + written++] = c == '\r' ? '\n' : c;
					}
					afterCr = c == '\r';
				}
			} while (written == 0);
			open = target[offset + written - 1] != '\n';
			return written;
		}

		@Override
		public void close() throws IOException {
			source.close();
		}
	}
}
