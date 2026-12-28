/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertProvider;

/** SAP HANA local-table MERGE provider. */
public class SapHanaBulkUpsertProvider implements BulkUpsertProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect != null && "SAP HANA".equalsIgnoreCase(dialect.getProductName()) && dialect.supportsMerge();
	}

	@Override
	public BulkUpsertExecutor create(final Dialect dialect) {
		return new SapHanaBulkUpsertExecutor(dialect);
	}
}
