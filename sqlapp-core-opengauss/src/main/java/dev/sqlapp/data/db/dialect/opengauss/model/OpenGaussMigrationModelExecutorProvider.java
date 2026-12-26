/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussSqlCompatibility;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * sqlapp Transform for openGauss databases in {@code PG} compatibility. An
 * Oracle-compatible ({@code A}) database has no provider: its empty-string and
 * {@code DATE} semantics have not been verified with model execution.
 */
public class OpenGaussMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof OpenGauss openGauss
				&& openGauss.getSqlCompatibility() == OpenGaussSqlCompatibility.PG;
	}

	@Override
	public MigrationModelExecutor create(final Dialect dialect) {
		return new OpenGaussMigrationModelExecutor(dialect);
	}
}
