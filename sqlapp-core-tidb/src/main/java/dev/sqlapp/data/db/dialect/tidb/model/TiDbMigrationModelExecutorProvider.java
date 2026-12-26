/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.tidb.TiDb75;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/** TiDB 7.5+ Transform provider; never selected for other MySQL-family products. */
public final class TiDbMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof TiDb75 && "TiDB".equalsIgnoreCase(dialect.getProductName());
	}
	@Override
	public MigrationModelExecutor create(Dialect dialect) { return new TiDbMigrationModelExecutor(dialect); }
}
