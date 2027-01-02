/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.bigquery.BigQuery;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertProvider;

/**
 * Provides staging-table {@code MERGE} bulk upsert execution for Google
 * BigQuery.
 */
public class BigQueryBulkUpsertProvider implements BulkUpsertProvider {

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof BigQuery;
	}

	@Override
	public BulkUpsertExecutor create(final Dialect dialect) {
		return new BigQueryBulkUpsertExecutor(dialect);
	}
}
