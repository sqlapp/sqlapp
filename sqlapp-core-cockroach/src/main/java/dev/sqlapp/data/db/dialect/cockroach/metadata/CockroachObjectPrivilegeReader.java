/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.sql.PostgresGrantObjectPrivilegeFactory;
import dev.sqlapp.data.db.metadata.ObjectPrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.ProductVersionInfo;

/**
 * Reads CockroachDB object privileges in bulk via {@code SHOW GRANTS FOR <roles>}
 * because {@code pg_class.relacl} is null on CockroachDB.
 */
public class CockroachObjectPrivilegeReader extends ObjectPrivilegeReader {
	private static final Set<String> OBJECT_TYPES = Set.of("TABLE", "SEQUENCE", "TYPE", "SCHEMA", "DATABASE");

	public CockroachObjectPrivilegeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<ObjectPrivilege> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<ObjectPrivilege> result = new ArrayList<>();
		try {
			final String currentDb = connection.getCatalog();
			final List<String> roles = readAllRoleNames(connection);
			if (roles.isEmpty()) {
				return result;
			}
			final String roleList = roles.stream().map(CockroachMetadata::quote).collect(Collectors.joining(", "));
			final Set<String> seen = new LinkedHashSet<>();
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT database_name, schema_name, object_name, object_type, "
							+ "grantee, privilege_type, is_grantable FROM [SHOW GRANTS FOR " + roleList + "] "
							+ "ORDER BY database_name, schema_name, object_type, object_name, grantee, privilege_type")) {
				while (rows.next()) {
					final String dbName = rows.getString("database_name");
					if (currentDb != null && dbName != null && !currentDb.equals(dbName)) {
						continue;
					}
					final String rawType = rows.getString("object_type");
					if (rawType == null) {
						continue;
					}
					final String objectType = rawType.trim().toUpperCase(Locale.ROOT);
					if (!OBJECT_TYPES.contains(objectType)) {
						continue;
					}
					final String schemaName = rows.getString("schema_name");
					final String rawObjectName = rows.getString("object_name");
					final String objectName = switch (objectType) {
					case "SCHEMA" -> schemaName;
					case "DATABASE" -> dbName;
					default -> rawObjectName;
					};
					if ("SCHEMA".equals(objectType) || "TABLE".equals(objectType) || "SEQUENCE".equals(objectType)
							|| "TYPE".equals(objectType)) {
						if (schemaName != null && !CockroachMetadata.userSchema(schemaName)) {
							continue;
						}
					}
					if (!CockroachMetadata.matches(context, "schemaName", schemaName)
							|| !CockroachMetadata.matches(context, "objectName", objectName)) {
						continue;
					}
					final String rawGrantee = rows.getString("grantee");
					final String grantee = "public".equalsIgnoreCase(rawGrantee) ? "PUBLIC" : rawGrantee;
					final String privilegeType = rows.getString("privilege_type");
					final boolean grantable = rows.getBoolean("is_grantable");
					final String dedupKey = dbName + "\0" + schemaName + "\0" + objectType + "\0" + objectName + "\0"
							+ grantee + "\0" + privilegeType + "\0" + grantable;
					if (!seen.add(dedupKey)) {
						continue;
					}
					final ObjectPrivilege privilege = new ObjectPrivilege();
					privilege.setCatalogName(dbName);
					privilege.setSchemaName(schemaName);
					privilege.setObjectName(objectName);
					privilege.setGranteeName(grantee);
					privilege.setPrivilege(privilegeType);
					privilege.setGrantable(grantable);
					if (!"TABLE".equals(objectType)) {
						privilege.getSpecifics().put(PostgresGrantObjectPrivilegeFactory.OBJECT_TYPE, objectType);
					}
					result.add(privilege);
				}
			}
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read CockroachDB object privileges", e);
		}
		return result;
	}

	static List<String> readAllRoleNames(final Connection connection) throws SQLException {
		final List<String> roles = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT rolname FROM pg_catalog.pg_roles ORDER BY rolname")) {
			while (rows.next()) {
				final String name = rows.getString(1);
				if (name != null && !name.isBlank()) {
					roles.add(name);
				}
			}
		}
		return roles;
	}
}
