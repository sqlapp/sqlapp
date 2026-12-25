/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.bulk.MySqlBulkInsertExecutor;

/**
 * The MySQL LOAD DATA executor for TiDB. TiDB rejects a column named both in
 * the column list and in the SET clause, so the column carrying the abort guard
 * is read through a user variable.
 */
public class TiDbBulkInsertExecutor extends MySqlBulkInsertExecutor {
	/**
	 * Creates the executor.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDbBulkInsertExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected boolean readsGuardedColumnThroughVariable() {
		return true;
	}
}
