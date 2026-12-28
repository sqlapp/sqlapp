/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.bulk.MySqlBulkUpsertProvider;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;

/** Staging-table bulk upsert for TiDB. */
public class TiDbBulkUpsertProvider extends MySqlBulkUpsertProvider {
	/** Creates the provider. */
	public TiDbBulkUpsertProvider() {
	}

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof TiDB;
	}

	@Override
	public BulkUpsertExecutor create(final Dialect dialect) {
		return new TiDbBulkUpsertExecutor(dialect);
	}
}
