/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import dev.sqlapp.data.db.dialect.bigquery.metadata.BigQueryFunctionReader;
import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropFunctionFactory;
import dev.sqlapp.data.schemas.Function;

/**
 * BigQuery {@code DROP FUNCTION} factory. A table function can only be dropped
 * with {@code DROP TABLE FUNCTION}; {@code DROP FUNCTION} also drops an
 * aggregate function.
 */
public class BigQueryDropFunctionFactory extends AbstractDropFunctionFactory<BigQuerySqlBuilder> {

	@Override
	protected void addDropObject(final Function obj, final BigQuerySqlBuilder builder) {
		builder._add(BigQueryFunctionReader.TABLE_FUNCTION
				.equalsIgnoreCase(obj.getSpecifics().get(BigQueryFunctionReader.ROUTINE_TYPE)) ? "DROP TABLE FUNCTION"
						: "DROP FUNCTION")
				.ifExists(getOptions().isDropIfExists()).space().name(obj, getOptions().isDecorateSchemaName());
	}
}
