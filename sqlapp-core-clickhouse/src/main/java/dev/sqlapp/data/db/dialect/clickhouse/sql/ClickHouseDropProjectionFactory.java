/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Projection;
import dev.sqlapp.data.schemas.Table;

public class ClickHouseDropProjectionFactory extends SimpleSqlFactory<Projection, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Projection projection) {
		if (projection.getTableName() == null)
			throw new IllegalArgumentException("ClickHouse projection requires source table");
		String schema = projection.getTableSchemaName() == null ? projection.getSchemaName()
				: projection.getTableSchemaName();
		var builder = createSqlBuilder()._add("ALTER TABLE ")
				.name(new Table(projection.getTableName()).setSchemaName(schema), getOptions().isDecorateSchemaName())
				._add(" DROP PROJECTION ")
				.name(projection.getSpecifics().getOrDefault("clickhouse.name", projection.getName()));
		return List.of(createOperation(builder.toString(), SqlType.DROP, projection));
	}
}
