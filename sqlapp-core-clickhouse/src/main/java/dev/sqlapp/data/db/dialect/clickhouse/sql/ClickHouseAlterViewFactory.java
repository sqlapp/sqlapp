/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import java.util.Objects;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Table;

/** Comment-only changes preserve the view definition and identity. */
public class ClickHouseAlterViewFactory extends SimpleSqlFactory<Table, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Table view) {
		throw new IllegalArgumentException("ClickHouse view ALTER requires an original/target Schema difference");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		var original = difference.getOriginal(Table.class);
		var target = difference.getTarget(Table.class);
		if (!Objects.equals(original.getName(), target.getName())
				|| !Objects.equals(original.getSchemaName(), target.getSchemaName()))
			throw new UnsupportedOperationException("ClickHouse view ALTER cannot rename or move a view");
		for (String property : difference.toDifference().getChangedProperties(getDialect()).keySet())
			if (!property.equals("remarks"))
				throw new UnsupportedOperationException(
						"ClickHouse view ALTER only supports remarks; changed property " + property);
		if (Objects.equals(original.getRemarks(), target.getRemarks()))
			return List.of();
		var comments = new ClickHouseSetCommentFactory();
		comments.setDialect(getDialect());
		comments.setOptions(getOptions());
		return comments.createSql(target).stream()
				.map(operation -> createOperation(operation.getSqlText(), SqlType.ALTER, original, target)).toList();
	}
}
