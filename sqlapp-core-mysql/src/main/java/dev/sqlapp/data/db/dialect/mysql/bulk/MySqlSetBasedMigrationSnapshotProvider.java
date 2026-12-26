/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.MySql;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotExecutor;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotProvider;

/** MySQL staging-table SCD2 provider. */
public class MySqlSetBasedMigrationSnapshotProvider implements SetBasedMigrationSnapshotProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof MySql && !"OceanBase MySQL".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public SetBasedMigrationSnapshotExecutor create(final Dialect dialect) {
		return new MySqlSetBasedMigrationSnapshotExecutor(dialect);
	}
}
