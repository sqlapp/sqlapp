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

/**
 * One problem in an imported file. {@link #toString()} leaves out the value,
 * because it can be personal data.
 *
 * @param line   physical file line or Java input record number, from 1
 * @param header column name in the file, or null
 * @param column column of the target table, or null
 * @param code   kind of problem
 * @param detail description without the value
 * @param value  the text that was read, or null
 */
public record ImportError(String file, long line, String header, String column, Code code, String detail,
		String value) {

	/** Kind of problem. */
	public enum Code {
		/** The file cannot be read as the stated format or charset; reading stopped. */
		MALFORMED,
		/**
		 * A header name that is no column, or a column that the import cannot write.
		 */
		UNKNOWN_COLUMN,
		/** Two headers for one column. */
		DUPLICATE_COLUMN,
		/** A column the operation needs is not in the file. */
		MISSING_COLUMN,
		/** A read-only column (including computed/ROWVERSION), generated or key column
		 * that the operation must not write. */
		READ_ONLY_COLUMN,
		/** A record has more or fewer fields than the header. */
		FIELD_COUNT,
		/** The text is no value of the column type. */
		INVALID_VALUE,
		/** The number does not fit the column, or digits would be lost. */
		OUT_OF_RANGE,
		/** The text is longer than the column. */
		TOO_LONG,
		/** NULL for a NOT NULL or a match-key column. */
		NULL_VALUE,
		/** Two records with the same key. */
		DUPLICATE_KEY,
		/** A value violated an {@link ImportValueValidator} constraint. */
		CONSTRAINT_VIOLATION
	}

	@Override
	public String toString() {
		return file + ":" + line + (header == null ? "" : " [" + header + "]") + " " + code + ": " + detail;
	}
}
