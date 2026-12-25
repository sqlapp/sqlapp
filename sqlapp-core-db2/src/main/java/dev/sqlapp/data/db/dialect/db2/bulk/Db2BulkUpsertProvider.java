/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertProvider;

/** DB2 staging-table MERGE provider. */
public class Db2BulkUpsertProvider implements BulkUpsertProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect != null && "DB2".equalsIgnoreCase(dialect.getProductName()) && dialect.supportsMerge();
	}

	@Override
	public BulkUpsertExecutor create(final Dialect dialect) {
		return new Db2BulkUpsertExecutor(dialect);
	}
}
