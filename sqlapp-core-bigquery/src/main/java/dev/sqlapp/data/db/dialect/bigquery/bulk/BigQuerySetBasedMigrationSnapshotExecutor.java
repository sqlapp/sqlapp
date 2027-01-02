/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.bulk;

import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.snapshot.AbstractStagingMigrationSnapshotExecutor;

/**
 * BigQuery {@code TEMP TABLE} staging for set-based SCD2 snapshots.
 */
public final class BigQuerySetBasedMigrationSnapshotExecutor extends AbstractStagingMigrationSnapshotExecutor {

	public BigQuerySetBasedMigrationSnapshotExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String createStageSql(final String stage, final String target, final List<String> columns) {
		return "CREATE TEMP TABLE " + stage + " AS SELECT " + list(columns, "t") + " FROM " + target
				+ " AS t WHERE 1=0";
	}

	@Override
	protected String updateTarget(final String target) {
		return "UPDATE " + target + " AS t";
	}
}
