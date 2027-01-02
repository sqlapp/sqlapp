/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.dialect.sybase.util.SybaseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.DbObject;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoutinePrivilege;

/**
 * SAP ASE grants on tables, views, columns and routines. A privilege in the state
 * {@code Revoke} is an exception to a grant to {@code public} or to a group.
 */
public final class SybasePrivilegeFactories {
	private static final Set<String> COLUMN = Set.of("SELECT", "UPDATE", "REFERENCES", "DECRYPT");
	private static final Set<String> OBJECT = Set.of("SELECT", "UPDATE", "REFERENCES", "DECRYPT", "INSERT", "DELETE",
			"TRUNCATE TABLE", "UPDATE STATISTICS", "DELETE STATISTICS", "TRANSFER TABLE");

	private SybasePrivilegeFactories() {
	}

	private record Permission(DbObject<?> source, String schema, String object, String column, String privilege,
			String grantee, String grantor, PrivilegeState state, boolean grantable, boolean role, String predicate) {
	}

	private static String name(final String value, final String label) {
		if (value == null || value.isBlank() || value.indexOf('\0') >= 0) {
			throw new IllegalArgumentException("SAP ASE privilege requires the " + label);
		}
		return "[" + value.replace("]", "]]") + "]";
	}

	private static Permission permission(final ObjectPrivilege value) {
		return new Permission(value, value.getSchemaName(), value.getObjectName(), null,
				value.getPrivilege(), value.getGranteeName(), value.getGrantorName(), value.getState(),
				value.isGrantable(), value.getGrantee() instanceof Role, value.getSpecifics().get("PREDICATE"));
	}

	private static Permission permission(final ColumnPrivilege value) {
		return new Permission(value, value.getSchemaName(), value.getObjectName(), name(value.getColumnName(), "column name"),
				value.getPrivilege(), value.getGranteeName(), value.getGrantorName(), value.getState(),
				value.isGrantable(), value.getGrantee() instanceof Role, value.getSpecifics().get("PREDICATE"));
	}

	private static Permission permission(final RoutinePrivilege value) {
		return new Permission(value, value.getSchemaName(), value.getObjectName(), null,
				value.getPrivilege(), value.getGranteeName(), value.getGrantorName(), value.getState(),
				value.isGrantable(), value.getGrantee() instanceof Role, value.getSpecifics().get("PREDICATE"));
	}

	private static SqlOperation operation(final Permission value, final Set<String> allowed, final boolean apply) {
		final String keyword = value.privilege() == null ? "" : value.privilege().trim().toUpperCase(Locale.ROOT);
		if (!allowed.contains(keyword)) {
			throw new IllegalArgumentException("Unsupported SAP ASE privilege: " + value.privilege());
		}
		if (value.state() == PrivilegeState.Deny) {
			throw new IllegalArgumentException("SAP ASE has no DENY");
		}
		if (value.predicate() != null) {
			throw new IllegalArgumentException(
					"The WHERE clause of a predicated privilege is not read: " + value.predicate());
		}
		final boolean grant = apply && value.state() != PrivilegeState.Revoke;
		final boolean toPublic = "public".equalsIgnoreCase(value.grantee());
		if (grant && value.grantable() && (toPublic || value.role())) {
			throw new IllegalArgumentException("SAP ASE WITH GRANT OPTION requires a user grantee");
		}
		final String schema = value.schema();
		final var sql = new StringBuilder(grant ? "GRANT " : "REVOKE ").append(keyword).append(" ON ");
		if (schema != null) {
			sql.append(name(schema, "schema name")).append('.');
		}
		sql.append(name(value.object(), "object name"));
		if (value.column() != null) {
			sql.append(" (").append(value.column()).append(')');
		}
		sql.append(grant ? " TO " : " FROM ").append(toPublic ? "public" : name(value.grantee(), "grantee name"));
		if (grant && value.grantable()) {
			sql.append(" WITH GRANT OPTION");
		}
		// Without the clause the owner is recorded, which every version understands
		final String grantor = value.grantor();
		if (grantor != null && !grantor.equals(schema == null ? "dbo" : schema)) {
			sql.append(" GRANTED BY ").append(name(grantor, "grantor name"));
		}
		return new SqlOperation(sql.toString(), grant ? SqlType.GRANT : SqlType.REVOKE, value.source());
	}

	public static class GrantObject extends SimpleSqlFactory<ObjectPrivilege, SybaseSqlBuilder> {
		@Override
		public List<SqlOperation> createSql(final ObjectPrivilege value) {
			return List.of(operation(permission(value), OBJECT, true));
		}
	}

	public static class RevokeObject extends SimpleSqlFactory<ObjectPrivilege, SybaseSqlBuilder> {
		@Override
		public List<SqlOperation> createSql(final ObjectPrivilege value) {
			return List.of(operation(permission(value), OBJECT, false));
		}
	}

	public static class GrantColumn extends SimpleSqlFactory<ColumnPrivilege, SybaseSqlBuilder> {
		@Override
		public List<SqlOperation> createSql(final ColumnPrivilege value) {
			return List.of(operation(permission(value), COLUMN, true));
		}
	}

	public static class RevokeColumn extends SimpleSqlFactory<ColumnPrivilege, SybaseSqlBuilder> {
		@Override
		public List<SqlOperation> createSql(final ColumnPrivilege value) {
			return List.of(operation(permission(value), COLUMN, false));
		}
	}

	public static class GrantRoutine extends SimpleSqlFactory<RoutinePrivilege, SybaseSqlBuilder> {
		@Override
		public List<SqlOperation> createSql(final RoutinePrivilege value) {
			return List.of(operation(permission(value), Set.of("EXECUTE"), true));
		}
	}

	public static class RevokeRoutine extends SimpleSqlFactory<RoutinePrivilege, SybaseSqlBuilder> {
		@Override
		public List<SqlOperation> createSql(final RoutinePrivilege value) {
			return List.of(operation(permission(value), Set.of("EXECUTE"), false));
		}
	}
}
