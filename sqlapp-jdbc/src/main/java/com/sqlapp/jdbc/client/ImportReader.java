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

import java.io.Closeable;
import java.io.IOException;
import java.util.List;

/**
 * Reads the records of an import file. Values are text or, for typed formats,
 * Java objects; null is NULL.
 */
interface ImportReader extends Closeable {

	/**
	 * A record and its physical start line (one-based record number for Parquet).
	 */
	record Line(long number, List<Object> values, List<String> names) {
		Line(final long number, final List<Object> values) {
			this(number, values, null);
		}
	}

	/** The file cannot be read as its format. */
	final class MalformedException extends IOException {
		private static final long serialVersionUID = 1L;
		private final long line;

		MalformedException(final long line, final String message, final Throwable cause) {
			super(message, cause);
			this.line = line;
		}

		long line() {
			return line;
		}
	}

	/**
	 * Next record or null. Positional formats return a header first; object records
	 * carry names.
	 */
	Line read() throws IOException;

	/** Fingerprint of the content; valid after {@link #read} returned null. */
	String fingerprint();
}
