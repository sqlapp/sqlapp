/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.postgres.bulk.PostgresBulkInsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkInsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkInsertProvider;

/**
 * openGauss bulk insert with {@code COPY ... FROM STDIN} through the
 * PostgreSQL JDBC driver's copy API.
 */
public class OpenGaussBulkInsertProvider implements BulkInsertProvider {
	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof OpenGauss;
	}

	@Override
	public BulkInsertExecutor create(final Dialect dialect) {
		return new PostgresBulkInsertExecutor(dialect);
	}
}
