/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerPermissions;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.AbstractDbObject;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.RoutinePrivilege;

/** Common state/identity validation for table/view, column and routine permissions. */
abstract class SqlServerPermissionFactory<T extends AbstractDbObject<T>> extends SimpleSqlFactory<T, SqlServerSqlBuilder> {
	private static final Set<String> OBJECT_PERMISSIONS = Set.of("ALTER", "CONTROL", "DELETE", "INSERT", "REFERENCES",
			"SELECT", "TAKE OWNERSHIP", "UPDATE", "VIEW DEFINITION");
	private static final Set<String> COLUMN_PERMISSIONS = Set.of("SELECT", "UPDATE", "REFERENCES");
	private static final Set<String> ROUTINE_KINDS = Set.of("P", "FN", "IF", "TF");
	private static final Set<String> OPTIONS = Set.of("OBJECT_TYPE", "CASCADE");

	protected boolean forceRevoke() { return false; }

	private record Permission(String schema, String object, String column, String grantee, String grantor,
			String privilege, PrivilegeState state, boolean grantable, boolean hierarchy, String specificName) { }

	@Override
	public List<SqlOperation> createSql(final T object) {
		final Permission permission;
		if (object instanceof ObjectPrivilege p) {
			permission = new Permission(p.getSchemaName(), p.getObjectName(), null, p.getGranteeName(), p.getGrantorName(),
					p.getPrivilege(), p.getState(), p.isGrantable(), p.isHierarchy(), p.getSpecificName());
		} else if (object instanceof ColumnPrivilege p) {
			permission = new Permission(p.getSchemaName(), p.getObjectName(), p.getColumnName(), p.getGranteeName(), p.getGrantorName(),
					p.getPrivilege(), p.getState(), p.isGrantable(), false, p.getSpecificName());
		} else if (object instanceof RoutinePrivilege p) {
			permission = new Permission(p.getSchemaName(), p.getObjectName(), null, p.getGranteeName(), p.getGrantorName(),
					p.getPrivilege(), p.getState(), p.isGrantable(), p.isHierarchy(), p.getSpecificName());
		} else throw new IllegalArgumentException("Expected ObjectPrivilege, ColumnPrivilege or RoutinePrivilege");
		final boolean column = object instanceof ColumnPrivilege;
		final boolean routine = object instanceof RoutinePrivilege;
		final var specifics = object.getSpecifics();
		final boolean redundantSpecificName = routine && permission.object() != null && permission.object().equals(permission.specificName());
		if (!OPTIONS.containsAll(specifics.keySet()) || (!column && !permission.hierarchy())
				|| (permission.specificName() != null && !redundantSpecificName)) {
			throw new IllegalArgumentException("SQL Server permissions require hierarchy=true, no distinct specificName and known specifics only");
		}
		final String kind = specifics.get("OBJECT_TYPE");
		if (kind != null && !(routine ? ROUTINE_KINDS : Set.of("U", "V")).contains(kind)) {
			throw new IllegalArgumentException("SQL Server permission object kind does not match this factory's supported scope");
		}
		if (kind != null && permission.grantor() == null) {
			throw new IllegalArgumentException("Permission metadata grantor is not visible; supply grantorName before replay");
		}
		final String name = permission.privilege() == null ? "" : permission.privilege().trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
		if (!(routine ? SqlServerPermissions.supportsRoutinePermission(kind, name) : (column ? COLUMN_PERMISSIONS : OBJECT_PERMISSIONS).contains(name))) {
			throw new IllegalArgumentException("Unsupported SQL Server " + (routine ? "routine" : column ? "column" : "table/view") + " permission: " + name);
		}
		final var state = forceRevoke() ? PrivilegeState.Revoke
				: permission.state() == null ? PrivilegeState.Grant : permission.state();
		if (!forceRevoke() && state != PrivilegeState.Grant && permission.grantable()) {
			throw new IllegalArgumentException("DENY/REVOKE cannot carry WITH GRANT OPTION");
		}
		final boolean cascade = option(object, "CASCADE");
		if (state == PrivilegeState.Grant && cascade) {
			throw new IllegalArgumentException("CASCADE is only valid for DENY/REVOKE");
		}
		final var builder = createSqlBuilder()._add(state == PrivilegeState.Grant ? "GRANT " : state == PrivilegeState.Deny ? "DENY " : "REVOKE ");
		builder._add(name)._add(" ON OBJECT::")._add(SqlServerPrincipalNames.quote(permission.schema(), "schema name"))
				._add(".")._add(SqlServerPrincipalNames.quote(permission.object(), routine ? "routine name" : "table/view name"));
		if (column) builder._add(" (")._add(SqlServerPrincipalNames.quote(permission.column(), "column name"))._add(")");
		builder._add(state == PrivilegeState.Revoke ? " FROM " : " TO ")
				._add(SqlServerPrincipalNames.quote(permission.grantee(), "grantee name"));
		if (state == PrivilegeState.Grant && permission.grantable()) builder._add(" WITH GRANT OPTION");
		if (cascade) builder._add(" CASCADE");
		if (permission.grantor() != null) builder._add(" AS ")._add(SqlServerPrincipalNames.quote(permission.grantor(), "grantor name"));
		final List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, state == PrivilegeState.Revoke ? SqlType.REVOKE : SqlType.GRANT, object);
		return result;
	}


	private static boolean option(AbstractDbObject<?> object, String key) {
		final String value = object.getSpecifics().get(key);
		if (value == null && !object.getSpecifics().containsKey(key)) return false;
		if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) throw new IllegalArgumentException(key + " must be true or false");
		return Boolean.parseBoolean(value);
	}
}
