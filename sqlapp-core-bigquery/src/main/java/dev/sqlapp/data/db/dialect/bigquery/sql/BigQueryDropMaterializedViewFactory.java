/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import dev.sqlapp.data.db.dialect.bigquery.util.BigQuerySqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropMaterializedViewFactory;
import dev.sqlapp.data.schemas.MaterializedView;

/**
 * BigQuery {@code DROP MATERIALIZED VIEW} factory.
 */
public class BigQueryDropMaterializedViewFactory extends AbstractDropMaterializedViewFactory<BigQuerySqlBuilder> {

	@Override
	protected void addDropObject(final MaterializedView obj, final BigQuerySqlBuilder builder) {
		builder.drop().materialized().view().ifExists(getOptions().isDropIfExists()).space().name(obj,
				getOptions().isDecorateSchemaName());
	}
}
