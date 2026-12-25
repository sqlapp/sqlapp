/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertProvider;

/**
 * openGauss bulk upsert: COPY into a temporary staging table, then MERGE.
 */
public class OpenGaussBulkUpsertProvider implements BulkUpsertProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof OpenGauss;
	}

	@Override
	public BulkUpsertExecutor create(final Dialect dialect) {
		return new OpenGaussBulkUpsertExecutor(dialect);
	}
}
