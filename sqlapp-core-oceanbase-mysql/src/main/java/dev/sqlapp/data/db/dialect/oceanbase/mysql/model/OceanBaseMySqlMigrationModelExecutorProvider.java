/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * Separate provider so that ordinary MySQL and OceanBase resolve to their own
 * executors and ownership namespaces.
 */
public class OceanBaseMySqlMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	/** Creates the provider. */
	public OceanBaseMySqlMigrationModelExecutorProvider() {
	}
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof OceanBaseMySql43 && "OceanBase MySQL".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new OceanBaseMySqlMigrationModelExecutor(dialect);
	}
}
