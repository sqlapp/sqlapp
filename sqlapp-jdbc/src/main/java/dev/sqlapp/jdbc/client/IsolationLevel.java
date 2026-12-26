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

import java.sql.Connection;

/**
 * Transaction isolation level of
 * {@link SqlappJdbcClient#inTransaction(IsolationLevel, java.util.function.Function)}.
 * The database decides how it implements a level; some use a stricter one than
 * requested.
 */
public enum IsolationLevel {
	/** Changes of uncommitted transactions can be visible. */
	READ_UNCOMMITTED(Connection.TRANSACTION_READ_UNCOMMITTED),
	/** Only committed changes are visible. */
	READ_COMMITTED(Connection.TRANSACTION_READ_COMMITTED),
	/** A row that was read does not change when it is read again. */
	REPEATABLE_READ(Connection.TRANSACTION_REPEATABLE_READ),
	/** Concurrent transactions behave as if they ran one after another. */
	SERIALIZABLE(Connection.TRANSACTION_SERIALIZABLE);

	private final int jdbcValue;

	IsolationLevel(final int jdbcValue) {
		this.jdbcValue = jdbcValue;
	}

	/** The {@link Connection} constant of this level. */
	int jdbcValue() {
		return jdbcValue;
	}

	/**
	 * Whether a JDBC level gives at least the guarantees of this one. A vendor
	 * level, such as SNAPSHOT of SQL Server, has a higher number but does not make
	 * transactions serializable.
	 */
	boolean isSatisfiedBy(final int jdbcLevel) {
		return this == SERIALIZABLE ? jdbcLevel == jdbcValue : jdbcLevel >= jdbcValue;
	}

	/** The name of a JDBC level, for messages. */
	static String describe(final int jdbcLevel) {
		for (final IsolationLevel level : values()) {
			if (level.jdbcValue == jdbcLevel) {
				return level.name();
			}
		}
		return jdbcLevel == Connection.TRANSACTION_NONE ? "NONE" : "vendor level " + jdbcLevel;
	}
}
