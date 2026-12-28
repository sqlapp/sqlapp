/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.spanner.Spanner;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * Cloud Spanner model executor provider (sqlapp Transform). The executor checks
 * that the database uses the GoogleSQL dialect when a run is validated, because
 * the sqlapp dialect serves both Spanner dialects.
 */
public class SpannerMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Spanner && "Cloud Spanner".equals(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new SpannerMigrationModelExecutor(dialect);
	}
}
