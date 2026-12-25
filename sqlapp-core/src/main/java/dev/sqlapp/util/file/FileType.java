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
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.Charset;

import com.univocity.parsers.common.ArgumentUtils;

/**
 * Delimited text formats with their default settings. To change a setting, use
 * {@link CsvParser}, {@link CsvWriter}, {@link TsvParser} or {@link TsvWriter}
 * directly.
 */
public enum FileType {
	CSV() {
		@Override
		public CsvParser createParser(final Reader reader) {
			return new CsvParser(reader, settings -> {
			});
		}

		@Override
		public CsvWriter createWriter(final Writer writer) {
			return new CsvWriter(writer, settings -> {
			});
		}
	},
	/** Values separated by semicolons. */
	SSV() {
		@Override
		public CsvParser createParser(final Reader reader) {
			return new CsvParser(reader, settings -> settings.setDelimiter(';'));
		}

		@Override
		public CsvWriter createWriter(final Writer writer) {
			return new CsvWriter(writer, settings -> settings.setDelimiter(';'));
		}
	},
	TSV() {
		@Override
		public TsvParser createParser(final Reader reader) {
			return new TsvParser(reader, settings -> {
			});
		}

		@Override
		public TsvWriter createWriter(final Writer writer) {
			return new TsvWriter(writer, settings -> {
			});
		}
	};

	public abstract AbstractFileParser createParser(Reader reader);

	public abstract AbstractFileWriter createWriter(Writer writer);

	public AbstractFileParser createParser(final File file, final Charset charset) {
		return createParser(AbstractFileParser.reader(file, charset));
	}

	public AbstractFileParser createParser(final InputStream is, final Charset charset) {
		return createParser(AbstractFileParser.reader(is, charset));
	}

	public AbstractFileParser createParser(final File file, final String charset) {
		return createParser(AbstractFileParser.reader(file, charset));
	}

	public AbstractFileParser createParser(final InputStream is, final String charset) {
		return createParser(AbstractFileParser.reader(is, charset));
	}

	public AbstractFileWriter createWriter(final File file, final Charset charset) {
		return createWriter(ArgumentUtils.newWriter(file, charset));
	}

	public AbstractFileWriter createWriter(final OutputStream os, final Charset charset) {
		return createWriter(ArgumentUtils.newWriter(os, charset));
	}

	public AbstractFileWriter createWriter(final File file, final String charset) {
		return createWriter(ArgumentUtils.newWriter(file, charset));
	}

	public AbstractFileWriter createWriter(final OutputStream os, final String charset) {
		return createWriter(ArgumentUtils.newWriter(os, charset));
	}

}
