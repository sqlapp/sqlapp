/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateMaterializedViewFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery {@code CREATE MATERIALIZED VIEW} factory.
 */
public class BigQueryCreateMaterializedViewFactory extends AbstractCreateMaterializedViewFactory<BigQuerySqlBuilder> {

	@Override
	public List<SqlOperation> createSql(final MaterializedView obj) {
		if (!CommonUtils.isEmpty(obj.getDefinition())) {
			final List<SqlOperation> sqlList = CommonUtils.list();
			add(sqlList, createOperation(String.join("\n", obj.getDefinition()), SqlType.CREATE, obj));
			return sqlList;
		}
		return super.createSql(obj);
	}

	@Override
	protected void addCreateObject(final MaterializedView obj, final BigQuerySqlBuilder builder) {
		builder.create().materialized().view().ifNotExists(getOptions().isCreateIfNotExists()).space()
				.name(obj, getOptions().isDecorateSchemaName());
		if (!CommonUtils.isEmpty(obj.getRemarks())) {
			builder.space().options()._add("(description=").sqlChar(obj.getRemarks())._add(")");
		}
		builder.space().as().lineBreak()._add(obj.getStatement());
	}
}
