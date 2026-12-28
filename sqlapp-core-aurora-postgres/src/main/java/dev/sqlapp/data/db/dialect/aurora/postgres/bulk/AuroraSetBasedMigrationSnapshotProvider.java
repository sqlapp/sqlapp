/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.aurora.postgres.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.aurora.postgres.AuroraPostgreSQL;
import dev.sqlapp.data.db.dialect.postgres.bulk.PostgresSetBasedMigrationSnapshotProvider;

/** Reuses PostgreSQL execution with Aurora product identity. */
public class AuroraSetBasedMigrationSnapshotProvider extends PostgresSetBasedMigrationSnapshotProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof AuroraPostgreSQL;
	}
}
