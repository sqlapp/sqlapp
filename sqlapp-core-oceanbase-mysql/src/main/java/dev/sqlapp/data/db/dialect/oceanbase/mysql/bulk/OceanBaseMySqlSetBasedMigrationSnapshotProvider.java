/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotExecutor;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotProvider;

/**
 * Set-based SCD2 migration snapshot provider for OceanBase 4.3+ MySQL mode.
 * OceanBase 4.2 has no MySQL-compatible temporary tables, so no set-based
 * snapshot provider supports it and callers fall back to streaming.
 */
public class OceanBaseMySqlSetBasedMigrationSnapshotProvider implements SetBasedMigrationSnapshotProvider {
	/** Creates the provider. */
	public OceanBaseMySqlSetBasedMigrationSnapshotProvider() {
	}

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof OceanBaseMySql43;
	}

	@Override
	public SetBasedMigrationSnapshotExecutor create(final Dialect dialect) {
		return new OceanBaseMySqlSetBasedMigrationSnapshotExecutor(dialect);
	}
}
