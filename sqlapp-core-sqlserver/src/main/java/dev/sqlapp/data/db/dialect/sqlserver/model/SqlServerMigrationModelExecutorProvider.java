/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.sqlserver.SqlServer2000;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/** Runtime preflight enforces the SQL Server 2016+ Transform feature gate. */
public final class SqlServerMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof SqlServer2000 && dialect.getProductName().equalsIgnoreCase("Microsoft SQL Server");
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new SqlServerMigrationModelExecutor(dialect);
	}
}
