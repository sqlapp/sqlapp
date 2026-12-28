/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

/** SQLite JDBC batch insert executor. */
public class SqliteBulkInsertExecutor extends JdbcBatchBulkInsertExecutor {
	public SqliteBulkInsertExecutor(final Dialect dialect) {
		super(dialect);
	}
}
