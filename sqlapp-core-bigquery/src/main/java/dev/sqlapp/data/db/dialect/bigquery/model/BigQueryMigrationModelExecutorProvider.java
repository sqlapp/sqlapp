/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.bigquery.BigQuery;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * Google BigQuery model executor provider (sqlapp Transform).
 */
public class BigQueryMigrationModelExecutorProvider implements MigrationModelExecutorProvider {

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof BigQuery && "BigQuery".equals(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(final Dialect dialect) {
		return new BigQueryMigrationModelExecutor(dialect);
	}
}
