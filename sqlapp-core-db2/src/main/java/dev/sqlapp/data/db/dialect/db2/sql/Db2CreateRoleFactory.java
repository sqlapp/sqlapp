/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import dev.sqlapp.data.schemas.Role;

public class Db2CreateRoleFactory extends AbstractCreateNamedObjectFactory<Role, Db2SqlBuilder> {
	@Override
	protected void addCreateObject(Role role, Db2SqlBuilder builder) {
		builder.create().space()._add("ROLE").space().name(role.getName());
	}
}
