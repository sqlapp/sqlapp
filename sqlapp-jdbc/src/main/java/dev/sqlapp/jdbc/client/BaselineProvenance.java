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
 * Where the baseline of a {@link SchemaDeclaration} comes from. It decides how
 * a declared SQL expression, such as a CHECK condition, is compared with the
 * baseline text.
 */
public enum BaselineProvenance {
	/**
	 * Exported from a database, or of unknown origin. The database may have
	 * rewritten an expression, so a text difference that remains after the
	 * trivial normalization fails instead of generating change SQL.
	 */
	EXPORTED_OR_UNKNOWN,
	/**
	 * The reviewed candidate of a previous declaration run, verified by the caller,
	 * for example against the fingerprint in its report. A text difference of an
	 * expression that the previous scope manages is an intended change.
	 */
	DECLARATION_CANDIDATE
}
