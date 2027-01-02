/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

/** {@code DROP USER}, once for each authentication plugin. */
public class Firebird30DropUserFactory extends SimpleSqlFactory<User, FirebirdSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(User user) {
		Firebird30CreateUserFactory.name(user);
		List<SqlOperation> result = new ArrayList<>();
		for (String plugin : Firebird30CreateUserFactory.plugins(user)) {
			FirebirdSqlBuilder builder = createSqlBuilder();
			builder.setForceQuoteNames(true);
			builder._add("DROP USER ").name(user.getName());
			Firebird30CreateUserFactory.using(builder, plugin);
			addSql(result, builder, SqlType.DROP, user);
		}
		return result;
	}
}
