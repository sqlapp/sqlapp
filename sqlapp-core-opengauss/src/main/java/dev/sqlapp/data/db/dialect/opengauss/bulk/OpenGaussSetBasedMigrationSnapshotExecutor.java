/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.bulk;

import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.snapshot.AbstractStagingMigrationSnapshotExecutor;

/**
 * openGauss staging table for the shared set-based SCD2 flow. openGauss
 * rejects the {@code ON COMMIT DROP} that PostgreSQL uses ("ON COMMIT only
 * support PRESERVE ROWS or DELETE ROWS option"), so the stage is a session
 * temporary table that the shared cleanup drops after the executor's own
 * transaction. In a transaction owned by the caller the stage stays until the
 * session ends, as with the other dialects whose stage is not dropped at
 * commit.
 */
public final class OpenGaussSetBasedMigrationSnapshotExecutor extends AbstractStagingMigrationSnapshotExecutor {
	public OpenGaussSetBasedMigrationSnapshotExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String createStageSql(final String stage, final String target, final List<String> columns) {
		return "CREATE TEMPORARY TABLE " + stage + " ON COMMIT PRESERVE ROWS AS SELECT " + list(columns, "t")
				+ " FROM " + target + " t WITH NO DATA";
	}

	@Override
	protected String updateTarget(final String target) {
		return "UPDATE " + target + " AS t";
	}
}
