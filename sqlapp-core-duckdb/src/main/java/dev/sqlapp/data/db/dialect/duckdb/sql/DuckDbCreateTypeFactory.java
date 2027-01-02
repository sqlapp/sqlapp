/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.duckdb.util.DuckDbSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateTypeFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.util.CommonUtils;

/** {@code CREATE TYPE ... AS} a STRUCT, UNION, LIST or other DuckDB type. */
public class DuckDbCreateTypeFactory extends AbstractCreateTypeFactory<DuckDbSqlBuilder> {

	@Override
	protected void addCreateObject(final Type obj, final DuckDbSqlBuilder builder) {
		if (!CommonUtils.isEmpty(obj.getDefinition())) {
			builder._add(obj.getDefinition());
			return;
		}
		if (CommonUtils.isEmpty(obj.getStatement()) || !obj.getColumns().isEmpty()) {
			throw new IllegalArgumentException(
					"DuckDB type requires the type after AS as its statement, without columns: " + obj.getName());
		}
		builder.create().type().name(obj, getOptions().isDecorateSchemaName()).as().space()._add(obj.getStatement());
	}

	@Override
	protected void addOptions(final Type obj, final List<SqlOperation> sqlList) {
		if (obj.getRemarks() != null) {
			DuckDbSqlFactories.addComment(this, obj, sqlList);
		}
	}
}
