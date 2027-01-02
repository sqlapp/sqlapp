/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateSchemaFactory;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery {@code CREATE SCHEMA} (dataset) factory.
 */
public class BigQueryCreateSchemaFactory extends AbstractCreateSchemaFactory<BigQuerySqlBuilder> {

	@Override
	protected void addCreateObject(final Schema obj, final BigQuerySqlBuilder builder) {
		builder.create().schema().ifNotExists(getOptions().isCreateIfNotExists()).space().name(obj);
		if (!CommonUtils.isEmpty(obj.getRemarks())) {
			builder.space().options()._add("(description=").sqlChar(obj.getRemarks())._add(")");
		}
	}
}
