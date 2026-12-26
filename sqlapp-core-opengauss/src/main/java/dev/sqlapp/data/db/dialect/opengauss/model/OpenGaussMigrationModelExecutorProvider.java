/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * sqlapp Transform for openGauss databases in {@code PG} and Oracle-compatible
 * ({@code A}) compatibility, the modes that the dialect resolves. Model queries
 * run with the database's own semantics: in an {@code A} database an empty
 * string is NULL and {@code DATE} is {@code TIMESTAMP(0)}.
 */
public class OpenGaussMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof OpenGauss;
	}

	@Override
	public MigrationModelExecutor create(final Dialect dialect) {
		return new OpenGaussMigrationModelExecutor(dialect);
	}
}
