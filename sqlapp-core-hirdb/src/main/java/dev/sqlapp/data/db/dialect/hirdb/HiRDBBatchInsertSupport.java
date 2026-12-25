/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package dev.sqlapp.data.db.dialect.hirdb;

import java.sql.Connection;
import java.sql.SQLException;

import dev.sqlapp.data.schemas.Table;

/** Native storage validation for the shared caller-owned JDBC batch path. */
final class HiRDBBatchInsertSupport {
	private HiRDBBatchInsertSupport() {
	}

	static void validate(Connection connection, Table table) throws SQLException {
		if (connection.getAutoCommit())
			return;
		String schema = table.getSchemaName();
		if (schema == null || schema.isBlank())
			schema = connection.getMetaData().getUserName();
		if (schema == null || schema.isBlank() || table.getName() == null || table.getName().isBlank())
			throw new SQLException("HiRDB transactional JDBC batch requires a resolved schema and table");
		try (var statement = connection.prepareStatement(
				"SELECT TABLE_TYPE, WITHOUT_ROLLBACK FROM MASTER.SQL_TABLES WHERE TABLE_SCHEMA=? AND TABLE_NAME=?")) {
			statement.setString(1, schema);
			statement.setString(2, table.getName());
			try (var rows = statement.executeQuery()) {
				if (!rows.next())
					throw new SQLException("HiRDB JDBC batch target does not exist: " + schema + "." + table.getName());
				String type = rows.getString(1), without = rows.getString(2);
				type = type == null ? null : type.strip();
				without = without == null ? null : without.strip();
				if ((!"BASE TABLE".equals(type) && !"GLOBAL TEMPORARY".equals(type))
						|| without != null && !"N".equals(without))
					throw new SQLException(
							"HiRDB caller-transaction JDBC batch requires a rollback-capable base/temporary table; "
									+ "views and WITHOUT ROLLBACK storage are not accepted: " + schema + "."
									+ table.getName());
				if (rows.next())
					throw new SQLException("Ambiguous HiRDB JDBC batch target: " + schema + "." + table.getName());
			}
		}
	}
}
