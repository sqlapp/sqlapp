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

import java.io.File;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.Charset;

public class TextFileWriter implements AutoCloseable {

	private final AbstractFileWriter fileWriter;

	public TextFileWriter(final AbstractFileWriter fileWriter) {
		this.fileWriter = fileWriter;
	}

	public TextFileWriter(final FileType fileType, final Writer writer) {
		this.fileWriter = fileType.createWriter(writer);
	}

	public TextFileWriter(final FileType fileType, final File file, final Charset charset) {
		this.fileWriter = fileType.createWriter(file, charset);
	}

	public TextFileWriter(final FileType fileType, final OutputStream os, final Charset charset) {
		this.fileWriter = fileType.createWriter(os, charset);
	}

	public TextFileWriter(final FileType fileType, final File file, final String charset) {
		this.fileWriter = fileType.createWriter(file, charset);
	}

	public TextFileWriter(final FileType fileType, final OutputStream os, final String charset) {
		this.fileWriter = fileType.createWriter(os, charset);
	}

	@Override
	public void close() throws Exception {
		fileWriter.close();
	}

	public void writeHeader(final String... arg) {
		this.fileWriter.writeHeader(arg);
	}

	public void writeRow(final String... arg) {
		this.fileWriter.writeRow(arg);
	}

	public void writeEmptyRow() {
		this.fileWriter.writeEmptyRow();
	}
}
