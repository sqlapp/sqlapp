/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouse;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/** ClickHouse model materialization SPI. */
public class ClickHouseMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof ClickHouse;
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new ClickHouseMigrationModelExecutor(dialect);
	}
}
