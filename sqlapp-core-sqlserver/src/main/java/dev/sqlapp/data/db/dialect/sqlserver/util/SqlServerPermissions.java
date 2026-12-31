/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.util;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.Locale;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.SqlServer2005;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.AbstractDbObject;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.RoutinePrivilege;

/** Schema-object permission commands within the current database and caller transaction. */
public final class SqlServerPermissions {
	private SqlServerPermissions() { }

	/** Applies GRANT (the default), DENY or the recorded REVOKE state. */
	public static List<SqlOperation> apply(Connection connection, ObjectPrivilege permission) throws SQLException {
		return execute(connection, permission, SqlType.GRANT, permission.getSchemaName(), permission.getObjectName());
	}

	public static List<SqlOperation> apply(Connection connection, ColumnPrivilege permission) throws SQLException {
		return execute(connection, permission, SqlType.GRANT, permission.getSchemaName(), permission.getObjectName());
	}

	/** Removes this explicit permission, including its grant option, without implicit CASCADE. */
	public static List<SqlOperation> revoke(Connection connection, ObjectPrivilege permission) throws SQLException {
		return execute(connection, permission, SqlType.REVOKE, permission.getSchemaName(), permission.getObjectName());
	}

	public static List<SqlOperation> revoke(Connection connection, ColumnPrivilege permission) throws SQLException {
		return execute(connection, permission, SqlType.REVOKE, permission.getSchemaName(), permission.getObjectName());
	}

	public static List<SqlOperation> apply(Connection connection, RoutinePrivilege permission) throws SQLException {
		return execute(connection, permission, SqlType.GRANT, permission.getSchemaName(), permission.getObjectName());
	}

	public static List<SqlOperation> revoke(Connection connection, RoutinePrivilege permission) throws SQLException {
		return execute(connection, permission, SqlType.REVOKE, permission.getSchemaName(), permission.getObjectName());
	}

	/** Generator vocabulary by native kind; null kind checks the union. This does not check authorization. */
	public static boolean supportsRoutinePermission(String kind, String permission) {
		if (kind != null && !Set.of("P", "FN", "IF", "TF").contains(kind)) return false;
		final String name = permission == null ? "" : permission.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
		if (Set.of("ALTER", "CONTROL", "TAKE OWNERSHIP", "VIEW DEFINITION").contains(name)) return true;
		if (kind == null) return Set.of("EXECUTE", "REFERENCES", "SELECT", "INSERT", "UPDATE", "DELETE").contains(name);
		return switch (kind) {
			case "P" -> "EXECUTE".equals(name);
			case "FN" -> Set.of("EXECUTE", "REFERENCES").contains(name);
			case "IF", "TF" -> Set.of("SELECT", "REFERENCES", "INSERT", "UPDATE", "DELETE").contains(name);
			default -> false;
		};
	}

	private static List<SqlOperation> execute(Connection connection, AbstractDbObject<?> permission, SqlType type,
			String schema, String object) throws SQLException {
		final var dialect = DialectResolver.getInstance().getDialect(connection);
		if (!(dialect instanceof SqlServer2005)) throw new IllegalArgumentException("SqlServerPermissions requires SQL Server 2005+");
		final var operations = dialect.createSqlFactoryRegistry().createSqlRequired(permission, type);
		if (permission.getCatalogName() != null) {
			try (var statement = connection.prepareStatement("SELECT CASE WHEN DB_ID(?)=DB_ID() THEN 1 ELSE 0 END")) {
				statement.setNString(1, permission.getCatalogName());
				try (var rows = statement.executeQuery()) {
					if (!rows.next() || rows.getInt(1) != 1) throw new IllegalArgumentException("Permission catalogName differs from the current SQL Server database; explicitly rebind the model or select the intended database");
				}
			}
		}
		try (var statement = connection.prepareStatement("SELECT o.type FROM sys.objects o JOIN sys.schemas s ON s.schema_id=o.schema_id WHERE s.name=? AND o.name=?")) {
			statement.setNString(1, schema); statement.setNString(2, object);
			try (var rows = statement.executeQuery()) {
				if (!rows.next()) throw new SQLException("Permission target is absent or not visible in the current SQL Server database");
				final var kinds = permission instanceof RoutinePrivilege ? List.of("P", "FN", "IF", "TF") : List.of("U", "V");
				if (!kinds.contains(rows.getString(1).trim())) throw new IllegalArgumentException("Permission target kind does not match the requested table/view or T-SQL routine scope");
				if (permission instanceof RoutinePrivilege p && !supportsRoutinePermission(rows.getString(1).trim(), p.getPrivilege())) {
					throw new IllegalArgumentException("Permission is unsupported for the actual SQL Server routine kind");
				}
			}
		}
		try (var statement = connection.createStatement()) {
			for (var operation : operations) statement.execute(operation.getSqlText());
		}
		return operations;
	}
}
