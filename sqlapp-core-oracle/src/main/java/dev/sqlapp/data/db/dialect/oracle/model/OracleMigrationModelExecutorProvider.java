/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oracle.Oracle;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

public final class OracleMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Oracle && "Oracle".equals(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		if (!(dialect instanceof dev.sqlapp.data.db.dialect.oracle.Oracle12c))
			throw new IllegalArgumentException("Oracle Transform requires Oracle Database 12.2 or later");
		return new OracleMigrationModelExecutor(dialect);
	}
}
