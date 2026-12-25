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

import com.univocity.parsers.common.AbstractWriter;

/**
 * Writes records of a text file. Close it to flush and close the output.
 */
public abstract class AbstractFileWriter implements AutoCloseable {

	private final AbstractWriter<?> writer;

	AbstractFileWriter(final AbstractWriter<?> writer) {
		this.writer = writer;
	}

	@Override
	public void close() {
		writer.close();
	}

	public void writeHeader(final String... arg) {
		this.writer.writeHeaders(arg);
	}

	public void writeRow(final String... arg) {
		this.writer.writeRow(arg);
	}

	public void writeEmptyRow() {
		this.writer.writeEmptyRow();
	}
}
