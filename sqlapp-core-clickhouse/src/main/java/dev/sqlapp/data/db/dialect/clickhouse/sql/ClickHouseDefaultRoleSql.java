/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseDefaultRoles;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.schemas.User;

final class ClickHouseDefaultRoleSql {
	private ClickHouseDefaultRoleSql() { }

	static String sql(Dialect dialect, User user, ClickHouseDefaultRoles selection) {
		ClickHouseCreateUserFactory.validateName(user);
		var sql = new ClickHouseSqlBuilder(dialect)._add("SET DEFAULT ROLE ").setAppendAutoSpace(false);
		if (selection.allGranted())
			sql._add(selection.roles().isEmpty() ? "ALL" : "ALL EXCEPT ");
		else if (selection.roles().isEmpty())
			sql._add("NONE");
		for (int i = 0; i < selection.roles().size(); i++) {
			if (i > 0)
				sql._add(", ");
			sql.name(selection.roles().get(i));
		}
		return sql._add(" TO ").name(user.getName()).toString();
	}
}
