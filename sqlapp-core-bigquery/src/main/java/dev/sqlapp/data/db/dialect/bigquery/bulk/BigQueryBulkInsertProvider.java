/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.bigquery.BigQuery;
import dev.sqlapp.jdbc.bulk.BulkInsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkInsertProvider;

/**
 * Provides bounded multi-row INSERT bulk execution for Google BigQuery.
 */
public class BigQueryBulkInsertProvider implements BulkInsertProvider {

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof BigQuery;
	}

	@Override
	public BulkInsertExecutor create(final Dialect dialect) {
		return new BigQueryBulkInsertExecutor(dialect);
	}
}
