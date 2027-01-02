/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.firebird.Firebird30;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotExecutor;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotProvider;

/** SCD2 provider for Firebird 3.0 and later, which have BOOLEAN for the current marker. */
public class FirebirdSetBasedMigrationSnapshotProvider implements SetBasedMigrationSnapshotProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof Firebird30;
	}

	@Override
	public SetBasedMigrationSnapshotExecutor create(final Dialect dialect) {
		return new FirebirdSetBasedMigrationSnapshotExecutor(dialect);
	}
}
