/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.bulk.BulkInsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkInsertProvider;

/** Sybase ASE JDBC batch provider. */
public class SybaseBulkInsertProvider implements BulkInsertProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect != null && "Adaptive Server Enterprise".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public BulkInsertExecutor create(final Dialect dialect) {
		return new SybaseBulkInsertExecutor(dialect);
	}
}
