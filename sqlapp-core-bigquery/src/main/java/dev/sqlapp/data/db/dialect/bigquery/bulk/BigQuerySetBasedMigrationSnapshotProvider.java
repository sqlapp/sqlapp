/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.bigquery.BigQuery;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotExecutor;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotProvider;

/**
 * BigQuery set-based SCD2 snapshot provider.
 */
public class BigQuerySetBasedMigrationSnapshotProvider implements SetBasedMigrationSnapshotProvider {

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof BigQuery;
	}

	@Override
	public SetBasedMigrationSnapshotExecutor create(final Dialect dialect) {
		return new BigQuerySetBasedMigrationSnapshotExecutor(dialect);
	}
}
