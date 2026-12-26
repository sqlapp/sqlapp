/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractInsertFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/**
 * SELECT preserves native result types; VALUES would infer away small Variant
 * tags.
 */
public class ClickHouseInsertFactory extends AbstractInsertFactory<ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Table table) {
		if (table.getColumns().stream().noneMatch(c -> c.getDataType() == DataType.OTHER))
			return super.createSql(table);
		var builder = createSqlBuilder();
		var signature = createSqlSignature(table);
		var columns = table.getColumns().stream().filter(this::isInsertable).toList();
		if (columns.isEmpty())
			throw new IllegalArgumentException("ClickHouse INSERT requires writable columns: " + table.getName());
		builder._add("INSERT INTO ").name(table, getOptions().isDecorateSchemaName()).space()
				.brackets(() -> builder.names(columns));
		builder.lineBreak()._add("SELECT ");
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0)
				builder._add(", ");
			builder._add(getValueDefinitionForInsert(columns.get(i), signature));
		}
		return List.of(createOperation(builder.toString(), SqlType.INSERT, table));
	}
}
