/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Schema;

/**
 * BigQuery {@code DROP SCHEMA} (dataset) factory.
 */
public class BigQueryDropSchemaFactory extends AbstractDropNamedObjectFactory<Schema, BigQuerySqlBuilder> {

	@Override
	protected void addDropObject(final Schema obj, final BigQuerySqlBuilder builder) {
		builder.drop().schema().ifExists(getOptions().isDropIfExists()).space().name(obj);
	}
}
