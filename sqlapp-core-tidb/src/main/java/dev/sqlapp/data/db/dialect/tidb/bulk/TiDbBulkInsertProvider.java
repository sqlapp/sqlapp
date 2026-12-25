/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.bulk.MySqlBulkInsertProvider;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.jdbc.bulk.BulkInsertExecutor;

/** LOAD DATA LOCAL INFILE bulk insert for TiDB. */
public class TiDbBulkInsertProvider extends MySqlBulkInsertProvider {
	/** Creates the provider. */
	public TiDbBulkInsertProvider() {
	}

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof TiDB;
	}

	@Override
	public BulkInsertExecutor create(final Dialect dialect) {
		return new TiDbBulkInsertExecutor(dialect);
	}
}
