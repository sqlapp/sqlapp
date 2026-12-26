/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.databricks.Databricks13_3;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * Databricks model executor provider (sqlapp Transform), for Databricks Runtime
 * 13.3 and later and SQL warehouses: declared TIMESTAMP columns need
 * {@code TIMESTAMP_NTZ}.
 */
public class DatabricksMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Databricks13_3 && "Databricks".equals(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new DatabricksMigrationModelExecutor(dialect);
	}
}
