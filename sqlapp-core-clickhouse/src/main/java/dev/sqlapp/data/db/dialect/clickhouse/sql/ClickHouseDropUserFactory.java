/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

public class ClickHouseDropUserFactory extends SimpleSqlFactory<User, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(User user) {
		ClickHouseCreateUserFactory.validateName(user);
		return List.of(createOperation(createSqlBuilder()._add("DROP USER ").name(user.getName()).toString(), SqlType.DROP, user));
	}
}
