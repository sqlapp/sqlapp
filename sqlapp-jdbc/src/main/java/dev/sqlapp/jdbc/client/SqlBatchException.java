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

import java.util.List;

/**
 * JDBC failure of a SQL batch. Counts include completed groups and any counts
 * returned by the failing group, in input order, including EXECUTE_FAILED.
 * Counts describe execution, not commits: owned transactions are rolled back;
 * joined transactions must be rolled back by their owner. The SQLException
 * cause retains driver diagnostics and chained exceptions.
 */
public final class SqlBatchException extends WriteException {
	private static final long serialVersionUID = 1L;
	private final List<Long> updateCounts;

	SqlBatchException(final String identity, final List<Long> counts, final java.sql.SQLException cause) {
		super(identity, "SQL batch failed: " + cause.getMessage(), Reason.EXECUTION_FAILED, cause);
		this.updateCounts = List.copyOf(counts);
	}

	/** Driver-reported counts; inputs beyond this list have no reported result. */
	public List<Long> getUpdateCounts() {
		return updateCounts;
	}
}
