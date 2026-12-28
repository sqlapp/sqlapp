/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.bulk.BulkInsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkInsertProvider;

/** Firebird JDBC batch provider. */
public class FirebirdBulkInsertProvider implements BulkInsertProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect != null && "Firebird".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public BulkInsertExecutor create(final Dialect dialect) {
		return new FirebirdBulkInsertExecutor(dialect);
	}
}
