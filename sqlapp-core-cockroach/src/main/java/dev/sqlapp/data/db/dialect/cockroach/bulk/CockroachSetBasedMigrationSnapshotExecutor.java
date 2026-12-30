/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.bulk;

import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.snapshot.AbstractStagingMigrationSnapshotExecutor;

/**
 * CockroachDB staging-table SCD2 executor. Uses a uniquely named ordinary table
 * because experimental temporary tables are disabled by default, and requires
 * an auto-commit connection so staging DDL does not implicitly commit a
 * caller-owned transaction.
 */
public final class CockroachSetBasedMigrationSnapshotExecutor extends AbstractStagingMigrationSnapshotExecutor {
	public CockroachSetBasedMigrationSnapshotExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String createStageSql(final String stage, final String target, final List<String> columns) {
		return "CREATE TABLE " + stage + " AS SELECT " + list(columns, "t") + " FROM " + target + " t LIMIT 0";
	}

	@Override
	protected String updateTarget(final String target) {
		return "UPDATE " + target + " AS t";
	}

	@Override
	public boolean supportsCallerTransactionAtomicity() {
		return false;
	}
}
