/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.util;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.SqlServer2005;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Role;

/** Database-role lifecycle in the current database, within the caller's transaction. */
public final class SqlServerRoles {
	private SqlServerRoles() { }

	public static List<SqlOperation> create(Connection connection, String name) throws SQLException {
		return create(connection, new Role(name));
	}

	/** An omitted owner uses the executing database principal, following SQL Server. */
	public static List<SqlOperation> create(Connection connection, Role role) throws SQLException {
		return execute(connection, role, SqlType.CREATE);
	}

	public static List<SqlOperation> drop(Connection connection, String name) throws SQLException {
		return drop(connection, new Role(name));
	}

	/** Missing roles, members, owned securables and permission failures are native errors. */
	public static List<SqlOperation> drop(Connection connection, Role role) throws SQLException {
		return execute(connection, role, SqlType.DROP);
	}

	private static List<SqlOperation> execute(Connection connection, Role role, SqlType type) throws SQLException {
		final var dialect = DialectResolver.getInstance().getDialect(connection);
		if (!(dialect instanceof SqlServer2005)) throw new IllegalArgumentException("SqlServerRoles requires SQL Server 2005+");
		final var operations = dialect.createSqlFactoryRegistry().createSqlRequired(role, type);
		if (role.getCatalogName() != null) {
			// Resolve database identity on the server, including its identifier casing rules.
			try (var statement = connection.prepareStatement("SELECT CASE WHEN DB_ID(?) = DB_ID() THEN 1 ELSE 0 END")) {
				statement.setNString(1, role.getCatalogName());
				try (var rows = statement.executeQuery()) {
					if (!rows.next() || rows.getInt(1) != 1) {
						throw new IllegalArgumentException("Role catalogName differs from the current SQL Server database; select the intended database or explicitly rebind the model before executing");
					}
				}
			}
		}
		try (var statement = connection.createStatement()) {
			for (var operation : operations) statement.execute(operation.getSqlText());
		}
		return operations;
	}
}
