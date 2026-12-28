/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.h2.H2;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotExecutor;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotProvider;

/** H2 temporary-table SCD2 provider. */
public class H2SetBasedMigrationSnapshotProvider implements SetBasedMigrationSnapshotProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof H2;
	}

	@Override
	public SetBasedMigrationSnapshotExecutor create(final Dialect dialect) {
		return new H2SetBasedMigrationSnapshotExecutor(dialect);
	}
}
