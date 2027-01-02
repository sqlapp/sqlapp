/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

/**
 * CREATE USER with the password of the model. Metadata has no password, so the
 * caller supplies it; the SQL contains it in plain text.
 */
public class H2CreateUserFactory extends SimpleSqlFactory<User, H2SqlBuilder> {
	@Override
	public List<SqlOperation> createSql(User user) {
		if (user.getName() == null || user.getName().isBlank())
			throw new IllegalArgumentException("H2 CREATE USER requires a name");
		if (user.getPassword() == null)
			throw new IllegalArgumentException(
					"H2 CREATE USER requires a password; set it with User.setPassword: " + user.getName());
		if (user.getLockedAt() != null || user.getExpiredAt() != null || user.getDefaultSchemaName() != null)
			throw new IllegalArgumentException(
					"H2 users have no default schema and cannot be locked or expire: " + user.getName());
		var builder = createSqlBuilder(getDialect());
		builder._add("CREATE USER ")._add(getDialect().quote(user.getName()))._add(" PASSWORD ");
		builder.sqlChar(user.getPassword());
		if (user.isAdmin())
			builder._add(" ADMIN");
		var result = new ArrayList<SqlOperation>();
		addSql(result, builder, SqlType.CREATE, user);
		if (user.getRemarks() != null)
			result.addAll(getSqlFactoryRegistry().createSql(user, SqlType.SET_COMMENT));
		return result;
	}
}
