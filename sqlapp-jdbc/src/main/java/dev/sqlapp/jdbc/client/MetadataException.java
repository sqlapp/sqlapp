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
 * Failure to resolve or read a metadata request; JDBC causes remain accessible.
 */
public final class MetadataException extends SqlappJdbcException {
	private static final long serialVersionUID = 1L;

	/** Why metadata could not be returned. */
	public enum Reason {
		/** No visible object matches the requested identity. */
		NOT_FOUND,
		/** More than one visible object matches; qualify the name. */
		AMBIGUOUS,
		/**
		 * The dialect has no reader, or reading would switch the connection catalog.
		 */
		UNSUPPORTED,
		/** A reader or JDBC operation failed. */
		READ_FAILED
	}

	private final Reason reason;

	MetadataException(final String message, final String source, final Reason reason, final Throwable cause) {
		super(message, source, cause);
		this.reason = reason;
	}

	public Reason getReason() {
		return reason;
	}
}
