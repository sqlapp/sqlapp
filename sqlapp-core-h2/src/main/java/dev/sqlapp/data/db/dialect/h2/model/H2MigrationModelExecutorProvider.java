/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.h2.H2_200;
import dev.sqlapp.jdbc.bulk.MigrationModelExecutor;
import dev.sqlapp.jdbc.bulk.MigrationModelExecutorProvider;

/** Model execution for H2 2.x; H2 1.x metadata support remains unchanged. */
public class H2MigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof H2_200 && "H2".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(final Dialect dialect) {
		return new H2MigrationModelExecutor(dialect);
	}
}
