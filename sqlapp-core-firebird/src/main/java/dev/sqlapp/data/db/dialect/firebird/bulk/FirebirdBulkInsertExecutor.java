/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

/** Firebird Jaybird JDBC batch insert executor. */
public class FirebirdBulkInsertExecutor extends JdbcBatchBulkInsertExecutor {

	public FirebirdBulkInsertExecutor(final Dialect dialect) {
		super(dialect);
	}
}
