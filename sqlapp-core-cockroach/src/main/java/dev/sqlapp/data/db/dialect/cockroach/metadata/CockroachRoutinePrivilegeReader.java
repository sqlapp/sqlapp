/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.RoutinePrivilege;

/**
 * Reads CockroachDB function and procedure privileges in bulk via
 * {@code SHOW GRANTS FOR <roles>} paired with {@code pg_catalog.pg_proc} to
 * classify {@code FUNCTION} versus {@code PROCEDURE}.
 */
public class CockroachRoutinePrivilegeReader extends RoutinePrivilegeReader {
	private record RoutineMeta(String name, String kind) {
	}

	public CockroachRoutinePrivilegeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RoutinePrivilege> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<RoutinePrivilege> result = new ArrayList<>();
		try {
			final String currentDb = connection.getCatalog();
			final List<String> roles = CockroachObjectPrivilegeReader.readAllRoleNames(connection);
			if (roles.isEmpty()) {
				return result;
			}
			final Map<List<String>, RoutineMeta> routines = readRoutineMeta(connection);
			final String roleList = roles.stream().map(CockroachMetadata::quote).collect(Collectors.joining(", "));
			final Set<String> seen = new LinkedHashSet<>();
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT database_name, schema_name, object_name, object_type, "
							+ "grantee, privilege_type, is_grantable FROM [SHOW GRANTS FOR " + roleList + "] "
							+ "WHERE object_type = 'routine' "
							+ "ORDER BY database_name, schema_name, object_name, grantee, privilege_type")) {
				while (rows.next()) {
					final String dbName = rows.getString("database_name");
					if (currentDb != null && dbName != null && !currentDb.equals(dbName)) {
						continue;
					}
					final String schemaName = rows.getString("schema_name");
					if (schemaName == null || !CockroachMetadata.userSchema(schemaName)) {
						continue;
					}
					final String signature = rows.getString("object_name");
					if (signature == null) {
						continue;
					}
					final RoutineMeta meta = routines.get(List.of(schemaName, signature));
					final String routineName = meta != null ? meta.name() : routineNameFromSignature(signature);
					final String routineKind = meta != null ? meta.kind() : "FUNCTION";
					if (!CockroachMetadata.matches(context, "schemaName", schemaName)
							|| !CockroachMetadata.matches(context, "objectName", routineName)) {
						continue;
					}
					final String rawGrantee = rows.getString("grantee");
					final String grantee = "public".equalsIgnoreCase(rawGrantee) ? "PUBLIC" : rawGrantee;
					final String rawPrivilege = rows.getString("privilege_type");
					final String privilegeType = "ALL".equalsIgnoreCase(rawPrivilege) ? "EXECUTE" : rawPrivilege;
					final boolean grantable = rows.getBoolean("is_grantable");
					final String dedupKey = dbName + "\0" + schemaName + "\0" + signature + "\0" + grantee + "\0"
							+ privilegeType + "\0" + grantable;
					if (!seen.add(dedupKey)) {
						continue;
					}
					final RoutinePrivilege privilege = new RoutinePrivilege();
					privilege.setCatalogName(dbName);
					privilege.setSchemaName(schemaName);
					privilege.setObjectName(routineName);
					privilege.setSpecificName(signature);
					privilege.setGranteeName(grantee);
					privilege.setPrivilege(privilegeType);
					privilege.setGrantable(grantable);
					privilege.getSpecifics().put("ROUTINE_KIND", routineKind);
					result.add(privilege);
				}
			}
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read CockroachDB routine privileges", e);
		}
		return result;
	}

	private static Map<List<String>, RoutineMeta> readRoutineMeta(final Connection connection) throws SQLException {
		final Map<List<String>, RoutineMeta> map = new HashMap<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT n.nspname, p.proname, p.prokind, pg_get_function_identity_arguments(p.oid) "
								+ "FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace "
								+ "WHERE p.prokind IN ('f', 'p') "
								+ "AND n.nspname NOT IN ('pg_catalog', 'information_schema', 'crdb_internal')")) {
			while (rows.next()) {
				final String schema = rows.getString(1);
				final String name = rows.getString(2);
				final String kind = "p".equals(rows.getString(3)) ? "PROCEDURE" : "FUNCTION";
				final String args = rows.getString(4);
				final String signature = name + "(" + (args == null ? "" : args) + ")";
				map.put(List.of(schema, signature), new RoutineMeta(name, kind));
			}
		}
		return map;
	}

	private static String routineNameFromSignature(final String signature) {
		final int open = signature.indexOf('(');
		return open > 0 ? signature.substring(0, open) : signature;
	}
}
