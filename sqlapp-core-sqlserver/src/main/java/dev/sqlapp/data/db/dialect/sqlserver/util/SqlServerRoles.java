/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.util;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.SqlServer2005;
import dev.sqlapp.data.db.dialect.sqlserver.SqlServer2012;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.AbstractDbObject;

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

	/** Adds one direct edge on SQL Server 2012+; both principals must already exist. */
	public static List<SqlOperation> addMember(Connection connection, String roleName, String principalName) throws SQLException {
		return addMember(connection, new RoleMember().setMemberRoleName(roleName).setGranteeName(principalName));
	}

	public static List<SqlOperation> addMember(Connection connection, RoleMember membership) throws SQLException {
		return execute(connection, membership, SqlType.GRANT);
	}

	/** Removes one direct edge without changing other memberships or direct permissions. */
	public static List<SqlOperation> removeMember(Connection connection, String roleName, String principalName) throws SQLException {
		return removeMember(connection, new RoleMember().setMemberRoleName(roleName).setGranteeName(principalName));
	}

	public static List<SqlOperation> removeMember(Connection connection, RoleMember membership) throws SQLException {
		return execute(connection, membership, SqlType.REVOKE);
	}

	private static List<SqlOperation> execute(Connection connection, AbstractDbObject<?> role, SqlType type) throws SQLException {
		final var dialect = DialectResolver.getInstance().getDialect(connection);
		if (role instanceof RoleMember && !(dialect instanceof SqlServer2012)) {
			throw new IllegalArgumentException("SQL Server role membership execution requires SQL Server 2012+");
		}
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
