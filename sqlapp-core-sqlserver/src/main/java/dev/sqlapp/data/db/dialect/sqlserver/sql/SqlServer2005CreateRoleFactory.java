/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Role;

/** SQL Server 2005+ user-defined database roles; identifiers are raw names. */
public class SqlServer2005CreateRoleFactory extends SimpleSqlFactory<Role, SqlServerSqlBuilder> {
	private static final Set<String> FIXED = Set.of("public", "db_owner", "db_accessadmin", "db_securityadmin",
			"db_ddladmin", "db_backupoperator", "db_datareader", "db_datawriter", "db_denydatareader", "db_denydatawriter");
	private static final Set<String> SPECIFICS = Set.of("type", "owning_user_name", "owning_principal_id", "is_fixed_role");

	protected boolean isCreate() { return true; }

	@Override
	public List<SqlOperation> createSql(final Role role) {
		final String name = quote(role.getName(), "role name");
		if (FIXED.contains(role.getName().toLowerCase(Locale.ROOT))) {
			throw new IllegalArgumentException("SQL Server fixed database roles and public cannot be created or dropped");
		}
		final String type = role.getSpecifics().get("type");
		if (type == null && role.getId() != null) {
			throw new IllegalArgumentException("Unclassified role metadata requires specifics.type=DATABASE_ROLE before SQL Server role DDL generation");
		}
		if (type != null && !"DATABASE_ROLE".equals(type) && !"R".equals(type)) {
			throw new IllegalArgumentException("Only SQL Server database roles are supported; application and server roles require separate DDL");
		}
		final String fixed = role.getSpecifics().get("is_fixed_role");
		if (fixed != null && !"false".equalsIgnoreCase(fixed) && !"0".equals(fixed)) {
			throw new IllegalArgumentException("SQL Server is_fixed_role must be false for a user-defined database role");
		}
		final var builder = createSqlBuilder()._add(isCreate() ? "CREATE ROLE " : "DROP ROLE ")._add(name);
		if (isCreate()) {
			if (role.isGrantable() || role.getRemarks() != null || !SPECIFICS.containsAll(role.getSpecifics().keySet())) {
				throw new IllegalArgumentException("SQL Server CREATE ROLE supports only owning_user_name and reader metadata (type, owning_principal_id, is_fixed_role); grants and comments require separate DDL");
			}
			final String owner = role.getSpecifics().get("owning_user_name");
			if (owner != null) builder._add(" AUTHORIZATION ")._add(quote(owner, "owner principal name"));
			else if (role.getSpecifics().containsKey("owning_principal_id")) {
				throw new IllegalArgumentException("SQL Server role owner is not visible; supply specifics.owning_user_name explicitly before recreation");
			}
		}
		final List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, isCreate() ? SqlType.CREATE : SqlType.DROP, role);
		return result;
	}

	private static String quote(final String value, final String label) {
		if (value == null || value.isBlank() || value.length() > 128
				|| value.codePoints().anyMatch(Character::isISOControl)
				|| !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
			throw new IllegalArgumentException("SQL Server " + label + " requires 1..128 UTF-16 units without control characters or malformed Unicode");
		}
		return "[" + value.replace("]", "]]") + "]";
	}
}
