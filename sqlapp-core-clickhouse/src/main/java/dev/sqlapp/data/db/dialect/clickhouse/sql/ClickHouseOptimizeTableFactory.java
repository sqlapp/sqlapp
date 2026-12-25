/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Ordinary OPTIMIZE; never silently force FINAL or DEDUPLICATE. */
public class ClickHouseOptimizeTableFactory extends SimpleSqlFactory<Table, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Table table) {
		return List.of(createOperation(
				createSqlBuilder()._add("OPTIMIZE TABLE ").name(table, getOptions().isDecorateSchemaName()).toString(),
				SqlType.OPTIMIZE, table));
	}
}
