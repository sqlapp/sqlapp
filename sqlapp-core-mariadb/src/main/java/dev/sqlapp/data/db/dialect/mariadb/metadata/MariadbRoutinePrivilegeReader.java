/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlRoutinePrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Explicit FUNCTION/PROCEDURE grants in one batch, preserving users and roles. */
public class MariadbRoutinePrivilegeReader extends MySqlRoutinePrivilegeReader {
	public MariadbRoutinePrivilegeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RoutinePrivilege> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo version) {
		final List<RoutinePrivilege> result = new ArrayList<>();
		// Roles and mysql.user.is_role were introduced in 10.0.5.
		final String query = version.lt(10, 0, 5) ? "routinePrivilegesLegacy.sql" : "routinePrivileges.sql";
		execute(connection, getSqlNodeCache(MariadbRoutinePrivilegeReader.class).getString(query), context,
				new ResultSetNextHandler() {
					@Override
					public void handleResultSetNext(final ExResultSet rs) throws SQLException {
						result.addAll(createPrivileges(rs));
					}
				});
		resolvePackageGrants(connection,result);
		return result;
	}

	/** Resolves the legacy UTF-8-as-latin1 identifiers stored by native package GRANT.
	 * One additional bulk read only when package grants exist; never guess an owner or write system tables. */
	void resolvePackageGrants(Connection connection,List<RoutinePrivilege> privileges) {
		var packages=privileges.stream().filter(p->p.getSpecifics().get("ROUTINE_KIND").startsWith("PACKAGE")).toList();
		if(packages.isEmpty()) return;
		var candidates=new java.util.HashMap<java.util.List<String>,java.util.Set<java.util.List<String>>>();
		try(var statement=connection.createStatement();var rows=statement.executeQuery(
				"SELECT db,name,type,CONVERT(CONVERT(CAST(db AS BINARY) USING latin1) USING utf8mb4),"
				+"CONVERT(CONVERT(CAST(name AS BINARY) USING latin1) USING utf8mb4) FROM mysql.proc WHERE type IN ('PACKAGE','PACKAGE BODY')")) {
			while(rows.next()) {
				var nativeId=List.of(rows.getString(1),rows.getString(2),rows.getString(3));
				for(var key:List.of(grantKey(nativeId.get(0),nativeId.get(1),nativeId.get(2)),grantKey(rows.getString(4),rows.getString(5),nativeId.get(2))))
					candidates.computeIfAbsent(key,k->new java.util.HashSet<>()).add(nativeId);
			}
		} catch(SQLException failure) {throw new IllegalStateException("Package grant identity resolution requires SELECT on mysql.proc (db,name,type)",failure);}
		for(var privilege:packages) {
			String kind=privilege.getSpecifics().get("ROUTINE_KIND");
			var matches=candidates.getOrDefault(grantKey(privilege.getSchemaName(),privilege.getObjectName(),kind),java.util.Set.of());
			if(matches.size()>1) throw new IllegalArgumentException("Ambiguous MariaDB package grant identity: "+privilege.getSchemaName()+"."+privilege.getObjectName());
			if(matches.isEmpty()) {privilege.getSpecifics().put("mariadb_package_grant_resolution","ORPHAN");continue;}
			var actual=matches.iterator().next();
			if(!actual.get(0).equals(privilege.getSchemaName()) || !actual.get(1).equals(privilege.getObjectName())) {
				privilege.getSpecifics().put("mariadb_raw_grant_schema",privilege.getSchemaName());
				privilege.getSpecifics().put("mariadb_raw_grant_name",privilege.getObjectName());
			}
			privilege.setSchemaName(actual.get(0));privilege.setObjectName(actual.get(1));privilege.setSpecificName(kind+":"+actual.get(1));
			privilege.getSpecifics().put("mariadb_package_grant_resolution","CATALOG");
		}
	}
	private static List<String> grantKey(String schema,String name,String kind) {
		return List.of(schema,name.toLowerCase(java.util.Locale.ROOT),kind);
	}

	@Override
	protected boolean supportsRoutineKind(String kind) {
		return super.supportsRoutineKind(kind) || getDialect() instanceof dev.sqlapp.data.db.dialect.mariadb.Mariadb10_35
				&& ("PACKAGE".equalsIgnoreCase(kind) || "PACKAGE BODY".equalsIgnoreCase(kind));
	}

	@Override
	protected List<RoutinePrivilege> createPrivileges(final ExResultSet rs) throws SQLException {
		final String kind = getString(rs, "Routine_type");
		if (!supportsRoutineKind(kind))
			throw new IllegalArgumentException("Unsupported routine kind for this MariaDB version: " + kind);
		final String role = getString(rs, "is_role");
		if (!"Y".equals(role) && !"N".equals(role))
			throw new IllegalArgumentException("Cannot resolve MariaDB routine privilege grantee as a user or role");
		final var privileges = super.createPrivileges(rs);
		if ("Y".equals(role)) {
			final String name = getString(rs, "User");
			if (name == null || name.isBlank() || !"".equals(getString(rs, "Host")))
				throw new IllegalArgumentException("MariaDB routine role grant requires a role name and an empty host");
			for (final var privilege : privileges) {
				privilege.setGrantee(new Role(name));
				privilege.getSpecifics().put("GRANTEE_KIND", "ROLE");
			}
		}
		return privileges;
	}
}
