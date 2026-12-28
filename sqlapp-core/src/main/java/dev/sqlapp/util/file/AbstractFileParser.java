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

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.Charset;
import java.util.function.BiConsumer;

import com.univocity.parsers.common.AbstractParser;
import com.univocity.parsers.common.ArgumentUtils;

/**
 * Reads records of a text file as arrays of values. Close it to close the
 * input.
 */
public abstract class AbstractFileParser implements AutoCloseable {

	private final AbstractParser<?> parser;

	private final Reader reader;

	private boolean startParsing = false;

	private long lineNumber = 0;

	AbstractFileParser(final AbstractParser<?> parser, final Reader reader) {
		this.parser = parser;
		this.reader = reader instanceof BufferedReader ? reader : new BufferedReader(reader);
	}

	static Reader reader(final File file, final Charset charset) {
		return ArgumentUtils.newReader(file, charset);
	}

	static Reader reader(final File file, final String charset) {
		return ArgumentUtils.newReader(file, charset);
	}

	static Reader reader(final InputStream is, final Charset charset) {
		return ArgumentUtils.newReader(is, charset);
	}

	static Reader reader(final InputStream is, final String charset) {
		return ArgumentUtils.newReader(is, charset);
	}

	public void beginParsing() {
		if (!startParsing) {
			parser.beginParsing(reader);
		}
		startParsing = true;
	}

	public String[] parseNext() {
		lineNumber++;
		return parser.parseNext();
	}

	public long getLineNumber() {
		return lineNumber;
	}

	/** Reads the next row, starting parsing on the first call. */
	public String[] read() throws IOException {
		beginParsing();
		return parser.parseNext();
	}

	public void readAll(final BiConsumer<String[], Long> cons) throws IOException {
		beginParsing();
		long i = 0;
		String[] row;
		while ((row = parser.parseNext()) != null) {
			cons.accept(row, i++);
		}
	}

	@Override
	public void close() {
		RuntimeException failure = null;
		try {
			reader.close();
		} catch (final Exception e) {
			failure = e instanceof RuntimeException runtime ? runtime : new IllegalStateException(e);
		}
		try {
			parser.stopParsing();
		} catch (final RuntimeException e) {
			if (failure == null) {
				failure = e;
			} else if (failure != e) {
				failure.addSuppressed(e);
			}
		}
		if (failure != null) {
			throw failure;
		}
	}

}
