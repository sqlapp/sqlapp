/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.bulk.MySqlSetBasedMigrationSnapshotExecutor;

/**
 * OceanBase 4.3+ MySQL-mode staging-table SCD2 executor.
 * <p>
 * OceanBase implicitly commits the open transaction on
 * {@code DROP TEMPORARY TABLE}, so this executor cannot preserve a
 * caller-owned transaction and requires an auto-commit connection.
 */
public final class OceanBaseMySqlSetBasedMigrationSnapshotExecutor extends MySqlSetBasedMigrationSnapshotExecutor {
	/**
	 * Creates the executor.
	 *
	 * @param dialect OceanBase 4.3+ MySQL-mode dialect
	 */
	public OceanBaseMySqlSetBasedMigrationSnapshotExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsCallerTransactionAtomicity() {
		return false;
	}
}
