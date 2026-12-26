/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

/** Oracle JDBC batch insert executor. */
public class OracleBulkInsertExecutor extends JdbcBatchBulkInsertExecutor {
	public OracleBulkInsertExecutor(final Dialect dialect) {
		super(dialect);
	}
}
