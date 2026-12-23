/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

/** HSQLDB JDBC batch insert executor. */
public class HsqlBulkInsertExecutor extends JdbcBatchBulkInsertExecutor {
	public HsqlBulkInsertExecutor(final Dialect dialect) {
		super(dialect);
	}
}
