/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateProcedureFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery {@code CREATE PROCEDURE} factory. Uses the complete executable
 * {@code definition} captured from {@code INFORMATION_SCHEMA.ROUTINES.ddl} when
 * present.
 */
public class BigQueryCreateProcedureFactory extends AbstractCreateProcedureFactory<BigQuerySqlBuilder> {

	@Override
	public List<SqlOperation> createSql(final Procedure obj) {
		if (!CommonUtils.isEmpty(obj.getDefinition())) {
			final List<SqlOperation> sqlList = CommonUtils.list();
			add(sqlList, createOperation(String.join("\n", obj.getDefinition()), SqlType.CREATE, obj));
			return sqlList;
		}
		return super.createSql(obj);
	}
}
