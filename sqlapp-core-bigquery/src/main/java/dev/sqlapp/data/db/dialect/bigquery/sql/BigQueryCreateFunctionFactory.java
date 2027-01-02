/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryFunctionReader;
import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateFunctionFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery {@code CREATE FUNCTION} factory. Uses the complete executable
 * {@code definition} captured from {@code INFORMATION_SCHEMA.ROUTINES.ddl} when
 * present.
 */
public class BigQueryCreateFunctionFactory extends AbstractCreateFunctionFactory<BigQuerySqlBuilder> {

	@Override
	public List<SqlOperation> createSql(final Function obj) {
		if (!CommonUtils.isEmpty(obj.getDefinition())) {
			final List<SqlOperation> sqlList = CommonUtils.list();
			add(sqlList, createOperation(String.join("\n", obj.getDefinition()), SqlType.CREATE, obj));
			return sqlList;
		}
		return super.createSql(obj);
	}

	@Override
	protected void addCreateObject(final Function obj, final BigQuerySqlBuilder builder) {
		if (!CommonUtils.isEmpty(obj.getLanguage()) && !"SQL".equalsIgnoreCase(obj.getLanguage())) {
			throw new UnsupportedOperationException(
					"CREATE of a BigQuery function in " + obj.getLanguage() + " requires its definition: " + obj.getName());
		}
		final String type = obj.getSpecifics().get(BigQueryFunctionReader.ROUTINE_TYPE);
		final boolean table = BigQueryFunctionReader.TABLE_FUNCTION.equalsIgnoreCase(type);
		builder._add("CREATE ")._add(CommonUtils.isEmpty(type) ? "FUNCTION" : type).space()
				.name(obj, getOptions().isDecorateSchemaName()).arguments(obj.getArguments());
		if (obj.getReturning() != null && obj.getReturning().getDataType() != null) {
			builder.lineBreak().returns().space()._add(obj.getReturning());
		}
		builder.lineBreak()._add(table ? "AS " : "AS (")._add(obj.getStatement())._add(table ? "" : ")");
	}
}
