/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertProvider;

/**
 * MySQL staging upsert for OceanBase 4.3+ MySQL mode, loading staging rows with
 * JDBC batches. OceanBase 4.2 has no MySQL-compatible temporary tables, so no
 * bulk upsert provider supports it.
 */
public class OceanBaseMySqlBulkUpsertProvider implements BulkUpsertProvider {
	/** Creates the provider. */
	public OceanBaseMySqlBulkUpsertProvider() {
	}

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof OceanBaseMySql43;
	}

	@Override
	public BulkUpsertExecutor create(final Dialect dialect) {
		return new OceanBaseMySqlBulkUpsertExecutor(dialect);
	}
}
