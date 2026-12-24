/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.vertica.Vertica;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotExecutor;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotProvider;

/** Vertica staging-table SCD2 provider (legacy module spelling retained). */
public class VerticaSetBasedMigrationSnapshotProvider implements SetBasedMigrationSnapshotProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof Vertica;
	}

	@Override
	public SetBasedMigrationSnapshotExecutor create(final Dialect dialect) {
		return new VerticaSetBasedMigrationSnapshotExecutor(dialect);
	}
}
