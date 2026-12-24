/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.aurora.postgres.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.aurora.postgres.AuroraPostgres14;
import dev.sqlapp.data.db.dialect.aurora.postgres.AuroraPostgres15;
import dev.sqlapp.data.db.dialect.aurora.postgres.AuroraPostgres16;
import dev.sqlapp.data.db.dialect.aurora.postgres.AuroraPostgres17;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * Separate Aurora identity, retaining the module's declared 14–17 baselines.
 */
public class AuroraPostgresMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return (dialect instanceof AuroraPostgres14 || dialect instanceof AuroraPostgres15
				|| dialect instanceof AuroraPostgres16 || dialect instanceof AuroraPostgres17)
				&& "Aurora PostgreSQL".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new AuroraPostgresMigrationModelExecutor(dialect);
	}
}
