/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateViewFactory;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.util.CommonUtils;

/**
 * BigQuery {@code CREATE VIEW} factory.
 */
public class BigQueryCreateViewFactory extends AbstractCreateViewFactory<BigQuerySqlBuilder> {

	@Override
	protected void addCreateObject(final View obj, final BigQuerySqlBuilder builder) {
		builder.create().view().ifNotExists(getOptions().isCreateIfNotExists()).space()
				.name(obj, getOptions().isDecorateSchemaName());
		if (!CommonUtils.isEmpty(obj.getRemarks())) {
			builder.space().options()._add("(description=").sqlChar(obj.getRemarks())._add(")");
		}
		builder.space().as().lineBreak()._add(obj.getStatement());
	}
}
