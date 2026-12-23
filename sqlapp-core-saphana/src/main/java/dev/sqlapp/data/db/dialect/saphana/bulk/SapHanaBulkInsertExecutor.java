/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

/** SAP HANA JDBC batch insert executor. */
public class SapHanaBulkInsertExecutor extends JdbcBatchBulkInsertExecutor {
	public SapHanaBulkInsertExecutor(final Dialect dialect) {
		super(dialect);
	}
}
