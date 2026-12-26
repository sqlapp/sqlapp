/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;

import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Role;

/** CREATE ROLE, its settings and its comment. */
public class PostgresCreateRoleFactory extends AbstractPostgresCreatePrincipalFactory<Role> {
	@Override
	public List<SqlOperation> createSql(final Role role) {
		return create(role, "ROLE", role.getName(), role.getSpecifics(), false, null, role.getRemarks());
	}
}
