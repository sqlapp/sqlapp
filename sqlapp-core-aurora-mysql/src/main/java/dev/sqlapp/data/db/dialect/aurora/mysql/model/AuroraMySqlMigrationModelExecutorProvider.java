/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.aurora.mysql.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql80;
import dev.sqlapp.data.db.dialect.aurora.mysql.AuroraMySql84;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * Separate provider to keep ordinary MySQL and Aurora product resolution
 * distinct.
 */
public class AuroraMySqlMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return (dialect instanceof AuroraMySql80 || dialect instanceof AuroraMySql84)
				&& "Aurora MySQL".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new AuroraMySqlMigrationModelExecutor(dialect);
	}
}
