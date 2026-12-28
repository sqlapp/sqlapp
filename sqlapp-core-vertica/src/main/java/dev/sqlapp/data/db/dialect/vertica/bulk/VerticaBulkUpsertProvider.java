/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertProvider;

/** Vertica COPY and MERGE provider. */
public class VerticaBulkUpsertProvider implements BulkUpsertProvider {
	@Override
	public boolean supports(final Dialect d) {
		return d != null && "Vertica".equalsIgnoreCase(d.getProductName()) && d.supportsMerge();
	}

	@Override
	public BulkUpsertExecutor create(final Dialect d) {
		return new VerticaBulkUpsertExecutor(d);
	}
}
