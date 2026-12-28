/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.Db2_1150;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * Db2 for Linux, UNIX and Windows 11.5+ model executor provider (sqlapp
 * Transform). Db2 for z/OS and Db2 for i are separate products and are not
 * resolved here. The dialect itself still supports older servers.
 */
public class Db2MigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Db2_1150 && "DB2".equals(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new Db2MigrationModelExecutor(dialect);
	}
}
