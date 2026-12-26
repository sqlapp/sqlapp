/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Schema;

public class ClickHouseDropDatabaseFactory extends SimpleSqlFactory<Schema, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Schema schema) {
		var builder = createSqlBuilder()._add("DROP DATABASE ").name(schema.getName());
		return List.of(createOperation(builder.toString(), SqlType.DROP, schema));
	}
}
