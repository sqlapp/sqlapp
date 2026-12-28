/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.alloydb.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB;
import dev.sqlapp.data.db.dialect.postgres.bulk.PostgresSetBasedMigrationSnapshotProvider;

/** Reuses PostgreSQL execution with AlloyDB product identity. */
public class AlloyDBSetBasedMigrationSnapshotProvider extends PostgresSetBasedMigrationSnapshotProvider {
	/** Creates the AlloyDB provider. */
	public AlloyDBSetBasedMigrationSnapshotProvider() {
	}

	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof AlloyDB;
	}
}
