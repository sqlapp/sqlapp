/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Role;

/** CREATE ROLE. The built-in role PUBLIC is not created. */
public class H2CreateRoleFactory extends SimpleSqlFactory<Role, H2SqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Role role) {
		var result = new ArrayList<SqlOperation>();
		if ("PUBLIC".equalsIgnoreCase(role.getName()))
			return result;
		if (role.getName() == null || role.getName().isBlank())
			throw new IllegalArgumentException("H2 CREATE ROLE requires a name");
		addSql(result, createSqlBuilder()._add("CREATE ROLE ")._add(getDialect().quote(role.getName())), SqlType.CREATE,
				role);
		if (role.getRemarks() != null)
			result.addAll(getSqlFactoryRegistry().createSql(role, SqlType.SET_COMMENT));
		return result;
	}
}
