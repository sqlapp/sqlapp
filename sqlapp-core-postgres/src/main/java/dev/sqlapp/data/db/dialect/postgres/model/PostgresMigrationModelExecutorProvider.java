/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-postgres.
 */
package dev.sqlapp.data.db.dialect.postgres.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.Postgres100;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * PostgreSQL 10+ model executor provider (sqlapp Transform). The dialect itself
 * still supports older servers.
 */
public class PostgresMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof Postgres100 && "PostgreSQL".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(final Dialect dialect) {
		return new PostgresMigrationModelExecutor(dialect);
	}
}
