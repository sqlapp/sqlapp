/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.alloydb.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB15;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB16;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB17;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * Dedicated provider; ordinary PostgreSQL and Aurora retain their own identity.
 */
public class AlloyDBMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return (dialect instanceof AlloyDB15 || dialect instanceof AlloyDB16 || dialect instanceof AlloyDB17)
				&& "AlloyDB".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new AlloyDBMigrationModelExecutor(dialect);
	}
}
