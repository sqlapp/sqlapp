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

import java.util.List;

/** Result of validating one or more files. */
public final class ImportReport {

	private final String file;
	private final List<String> files;
	private final ImportOperation operation;
	private final List<ImportError> errors;
	private final long readRows;
	private final boolean complete;

	ImportReport(final String file, final ImportOperation operation, final List<ImportError> errors,
			final long readRows, final boolean complete) {
		this(file, List.of(file), operation, errors, readRows, complete);
	}

	ImportReport(final String file, final List<String> files, final ImportOperation operation,
			final List<ImportError> errors, final long readRows, final boolean complete) {
		this.file = file;
		this.files = List.copyOf(files);
		this.operation = operation;
		this.errors = List.copyOf(errors);
		this.readRows = readRows;
		this.complete = complete;
	}

	public String getFile() {
		return file;
	}

	/** The validated files in execution order. */
	public List<String> getFiles() {
		return files;
	}

	public ImportOperation getOperation() {
		return operation;
	}

	/** The errors in file order, at most the configured maximum. */
	public List<ImportError> getErrors() {
		return errors;
	}

	/** Number of records that were checked, without the header. */
	public long getReadRows() {
		return readRows;
	}

	/**
	 * False when validation stopped before the end of the file, so that the rest
	 * was not checked.
	 */
	public boolean isComplete() {
		return complete;
	}

	/** True when the whole file was checked and has no errors. */
	public boolean isValid() {
		return complete && errors.isEmpty();
	}

	@Override
	public String toString() {
		final StringBuilder builder = new StringBuilder(file).append(": ").append(errors.size()).append(" error(s) in ")
				.append(readRows).append(" record(s) checked for ").append(operation);
		if (!complete) {
			builder.append("; the rest of the file was not checked");
		}
		return builder.toString();
	}
}
