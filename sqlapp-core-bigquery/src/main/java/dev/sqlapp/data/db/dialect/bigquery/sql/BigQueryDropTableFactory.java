/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropTableFactory;
import dev.sqlapp.data.schemas.Table;

/**
 * BigQuery {@code DROP TABLE} factory. A snapshot can only be dropped with
 * {@code DROP SNAPSHOT TABLE}.
 */
public class BigQueryDropTableFactory extends AbstractDropTableFactory<BigQuerySqlBuilder> {

	@Override
	protected void addDropObject(final Table obj, final BigQuerySqlBuilder builder) {
		builder._add("DROP ");
		if (BigQueryTableProperties.isType(obj, "SNAPSHOT")) {
			builder._add("SNAPSHOT ");
		} else if (BigQueryTableProperties.isType(obj, "EXTERNAL")) {
			builder._add("EXTERNAL ");
		}
		builder._add("TABLE").ifExists(getOptions().isDropIfExists()).space().name(obj,
				getOptions().isDecorateSchemaName());
	}
}
