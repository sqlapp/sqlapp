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

package dev.sqlapp.jdbc.sql;

import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.schemas.Row;

/**
 * An UPDATE or DELETE matched no row with the expected version: another
 * transaction changed or deleted the row after it was read.
 *
 * @see JdbcTreeDataSession#setVersionColumn(java.util.function.Function)
 */
public class OptimisticLockException extends SQLException {

	private static final long serialVersionUID = 1L;

	private final transient List<Row> rows;

	public OptimisticLockException(final String message, final List<Row> rows) {
		super(message);
		this.rows = List.copyOf(rows);
	}

	/** The rows that were not written; null after deserialization. */
	public List<Row> getRows() {
		return rows;
	}
}
