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
import java.util.List;
import java.util.NoSuchElementException;

import com.sqlapp.data.schemas.Row;
import com.sqlapp.data.schemas.Table;

/**
 * One or more validated files as rows of a table. Every iteration reads each
 * file again in order and fails when any file's content differs from the
 * validated one.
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

	/** Opens one file. */
	@FunctionalInterface
	interface Source {
		ImportReader open() throws IOException;
	}

	/** One validated file part with its own header mapping and fingerprint. */
	record Part(Source source, ImportColumns columns, String fingerprint, String file) {
	}

	private final ImportColumns primary;
	private final List<Part> parts;
	private final boolean typedValues;
	private ReadException failure;

	ImportRows(final ImportColumns primary, final List<Part> parts, final boolean typedValues) {
		this.primary = primary;
		this.parts = List.copyOf(parts);
		this.typedValues = typedValues;
	}

	/** The projected target table whose rows are read from the file(s). */
	@Override
	public Table table() {
		final Table table = primary.projection();
		table.setRowIteratorHandler(rows -> new FileIterator(table));
		return table;
	}

	/**
	 * The failure of reading, or null. An executor may wrap the exception of an
	 * iterator, so it is kept here.
	 */
	@Override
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
		private int partIndex;
		private Part currentPart;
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
						close();
					}
				} catch (final ImportReader.MalformedException | ImportValues.InvalidException e) {
					throw changed(currentFile(), e);
				} catch (final IOException e) {
					throw fail(new ReadException("Cannot read " + currentFile() + ": " + e, false, e));
				}
			}
			return next != null;
		}

		private String currentFile() {
			return currentPart != null ? currentPart.file() : parts.isEmpty() ? "" : parts.get(0).file();
		}

		private Row read() throws IOException, ImportValues.InvalidException {
			while (true) {
				if (reader == null) {
					if (partIndex >= parts.size()) {
						return null;
					}
					currentPart = parts.get(partIndex);
					reader = currentPart.source().open();
					reader.read();
				}
				ImportReader.Line line;
				do {
					line = reader.read();
					if (line == null) {
						final String actual = reader.fingerprint();
						closeCurrentReader();
						if (!actual.equals(currentPart.fingerprint())) {
							throw changed(currentPart.file(), null);
						}
						partIndex++;
						break;
					}
				} while (isBlank(line, currentPart.columns()));
				if (line == null) {
					continue;
				}
				final List<ImportColumns.Field> fields = currentPart.columns().fields();
				if (line.values().size() != fields.size()) {
					throw changed(currentPart.file(), null);
				}
				final Row row = table.newRow();
				for (int i = 0; i < line.values().size(); i++) {
					final ImportColumns.Field field = fields.get(i);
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
		}

		private void closeCurrentReader() throws IOException {
			if (reader != null) {
				final ImportReader current = reader;
				reader = null;
				current.close();
			}
		}

		private ReadException changed(final String file, final Exception cause) {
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
			closeCurrentReader();
		}
	}
}
