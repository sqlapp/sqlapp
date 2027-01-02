/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.hsql.util.HsqlSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

/**
 * CREATE USER with the password of the model. Metadata has no password, so the
 * caller supplies it; the SQL contains it in plain text.
 */
public class HsqlCreateUserFactory extends SimpleSqlFactory<User, HsqlSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(User user) {
		String name = HsqlCreateRoleFactory.identifier(user.getName());
		if (user.getPassword() == null)
			throw new IllegalArgumentException("HSQLDB CREATE USER requires a password; set it with User.setPassword: "
					+ user.getName());
		if (user.getLockedAt() != null || user.getExpiredAt() != null)
			throw new IllegalArgumentException("HSQLDB users cannot be locked or expire: " + user.getName());
		var result = new ArrayList<SqlOperation>();
		addSql(result, createSqlBuilder()._add("CREATE USER ")._add(name)._add(" PASSWORD '")
				._add(user.getPassword().replace("'", "''"))._add(user.isAdmin() ? "' ADMIN" : "'"), SqlType.CREATE, user);
		String schema = initialSchema(user);
		if (schema != null) {
			addSql(result, createSqlBuilder()._add("ALTER USER ")._add(name)._add(" SET INITIAL SCHEMA ")
					._add(HsqlCreateRoleFactory.identifier(schema)), SqlType.ALTER, user);
		}
		return result;
	}

	private static String initialSchema(User user) {
		String schema = user.getDefaultSchemaName() != null ? user.getDefaultSchemaName()
				: user.getSpecifics().get("initial_schema");
		return schema == null || schema.isBlank() ? null : schema;
	}
}
