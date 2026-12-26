/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Function;

public class ClickHouseDropFunctionFactory extends SimpleSqlFactory<Function, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Function function) {
		return List.of(createOperation(createSqlBuilder()._add("DROP FUNCTION ").name(function.getName()).toString(),
				SqlType.DROP, function));
	}
}
