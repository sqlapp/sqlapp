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

import java.io.IOException;
import java.util.Iterator;
import java.util.NoSuchElementException;

import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.Table;

/**
 * The validated file as rows of a table. Every iteration reads the file again
 * and fails at the end when its content is not the validated one.
 */
final class ImportRows implements RowInput {

	/** Stops an executor; it is also kept in {@link ImportRows#failure()}. */
	static final class ReadException extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final boolean changed;

		ReadException(final String message, final boolean changed, final Throwable cause) {
			super(message, cause);
			this.changed = changed;
		}

		/**
		 * Whether the file differs from the validated one; else it was not readable.
		 */
		boolean changed() {
			return changed;
		}
	}

	/** Opens the file. */
	@FunctionalInterface
	interface Source {
		ImportReader open() throws IOException;
	}

	private final Source source;
	private final ImportColumns columns;
	private final String fingerprint;
	private final String file;
	private final boolean typedValues;
	private ReadException failure;

	ImportRows(final Source source, final ImportColumns columns, final String fingerprint, final String file,
			final boolean typedValues) {
		this.source = source;
		this.columns = columns;
		this.fingerprint = fingerprint;
		this.file = file;
		this.typedValues = typedValues;
	}

	/** The projected target table whose rows are read from the file. */
	public Table table() {
		final Table table = columns.projection();
		table.setRowIteratorHandler(rows -> new FileIterator(table));
		return table;
	}

	/**
	 * The failure of reading, or null. An executor may wrap the exception of an
	 * iterator, so it is kept here.
	 */
	public ReadException failure() {
		return failure;
	}

	@Override
	public ImportException.Reason failureReason() {
		return failure != null && failure.changed() ? ImportException.Reason.FILE_CHANGED : ImportException.Reason.FILE;
	}

	/**
	 * A line without any text, which is no record unless the file has one column.
	 */
	static boolean isBlank(final ImportReader.Line line, final ImportColumns columns) {
		return columns.fields().size() > 1 && line.values().size() == 1 && line.values().get(0) == null;
	}

	private final class FileIterator implements Iterator<Row>, AutoCloseable {
		private final Table table;
		private ImportReader reader;
		private Row next;
		private boolean finished;

		private FileIterator(final Table table) {
			this.table = table;
		}

		@Override
		public boolean hasNext() {
			if (next == null && !finished) {
				try {
					next = read();
					if (next == null) {
						final String actual = reader.fingerprint();
						close();
						if (!actual.equals(fingerprint)) {
							throw changed(null);
						}
					}
				} catch (final ImportReader.MalformedException | ImportValues.InvalidException e) {
					throw changed(e);
				} catch (final IOException e) {
					throw fail(new ReadException("Cannot read " + file + ": " + e, false, e));
				}
			}
			return next != null;
		}

		private Row read() throws IOException, ImportValues.InvalidException {
			if (reader == null) {
				reader = source.open();
				reader.read();
			}
			ImportReader.Line line;
			do {
				line = reader.read();
				if (line == null) {
					return null;
				}
			} while (isBlank(line, columns));
			if (line.values().size() != columns.fields().size()) {
				throw changed(null);
			}
			final Row row = table.newRow();
			for (int i = 0; i < line.values().size(); i++) {
				final ImportColumns.Field field = columns.fields().get(i);
				if (field.column() != null) {
					final Object value = field.values().normalize(line.values().get(i));
					if (typedValues)
						field.values().putJava(row, value);
					else
						field.values().put(row, value);
				}
			}
			return row;
		}

		private ReadException changed(final Exception cause) {
			return fail(
					new ReadException(file + " changed between validation and loading; import it again", true, cause));
		}

		private ReadException fail(final ReadException e) {
			failure = e;
			try {
				close();
			} catch (final IOException closing) {
				e.addSuppressed(closing);
			}
			return e;
		}

		@Override
		public Row next() {
			if (!hasNext()) {
				throw new NoSuchElementException();
			}
			final Row row = next;
			next = null;
			return row;
		}

		@Override
		public void close() throws IOException {
			finished = true;
			if (reader != null) {
				final ImportReader current = reader;
				reader = null;
				current.close();
			}
		}
	}
}
