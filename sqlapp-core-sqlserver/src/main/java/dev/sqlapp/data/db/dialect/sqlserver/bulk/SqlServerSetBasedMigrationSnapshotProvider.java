/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sqlserver.SqlServer2000;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotExecutor;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotProvider;

/** SQL Server temporary-table SCD2 provider. */
public class SqlServerSetBasedMigrationSnapshotProvider implements SetBasedMigrationSnapshotProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof SqlServer2000;
	}

	@Override
	public SetBasedMigrationSnapshotExecutor create(final Dialect dialect) {
		return new SqlServerSetBasedMigrationSnapshotExecutor(dialect);
	}
}
