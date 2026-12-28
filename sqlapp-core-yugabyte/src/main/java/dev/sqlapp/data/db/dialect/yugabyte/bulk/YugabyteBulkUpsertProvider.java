/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.bulk.PostgresBulkUpsertExecutor;
import dev.sqlapp.data.db.dialect.yugabyte.Yugabyte11;
import dev.sqlapp.data.db.dialect.yugabyte.Yugabyte15;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertProvider;

/** YSQL provider reusing PostgreSQL temporary-table COPY and ON CONFLICT. */
public class YugabyteBulkUpsertProvider implements BulkUpsertProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Yugabyte11 || dialect instanceof Yugabyte15;
	}

	@Override
	public BulkUpsertExecutor create(Dialect dialect) {
		return new PostgresBulkUpsertExecutor(dialect);
	}
}
