/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Role;

/** Creates a hostless role; memberships and privileges are separate objects. */
public class MariadbCreateRoleFactory extends SimpleSqlFactory<Role, MySqlSqlBuilder> {
	protected boolean isCreate() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(final Role role) {
		if (getDialect().getCatalogReader().getRoleReader() == null)
			throw new IllegalArgumentException("CREATE/DROP ROLE requires MariaDB 10.0.5 or later");
		final String name = role.getName();
		if (name == null || name.isBlank() || name.indexOf('\0') >= 0)
			throw new IllegalArgumentException("MariaDB role name is required and must not contain NUL");
		if ("PUBLIC".equalsIgnoreCase(name) || "NONE".equalsIgnoreCase(name))
			throw new IllegalArgumentException("MariaDB PUBLIC and NONE are reserved and cannot be created or dropped as roles");
		if (isCreate() && role.isGrantable())
			throw new IllegalArgumentException("MariaDB role grantability belongs to each RoleMember admin flag, not Role.grantable");
		final var builder = createSqlBuilder();
		builder._add(isCreate() ? "CREATE ROLE " : "DROP ROLE ")._add(getDialect().quoteIdentifier(name));
		if (isCreate())
			builder._add(" WITH ADMIN CURRENT_USER");
		final List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, isCreate() ? SqlType.CREATE : SqlType.DROP, role);
		return result;
	}
}
