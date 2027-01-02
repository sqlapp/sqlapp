/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.h2.H2_200;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertProvider;

/** H2 2.x MERGE provider. */
public class H2BulkUpsertProvider implements BulkUpsertProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof H2_200 && "H2".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public BulkUpsertExecutor create(final Dialect dialect) {
		return new H2BulkUpsertExecutor(dialect);
	}
}
