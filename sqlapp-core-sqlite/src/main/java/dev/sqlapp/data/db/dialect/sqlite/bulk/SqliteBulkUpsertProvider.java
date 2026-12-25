/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertProvider;

/** SQLite 3.24+ ON CONFLICT provider. */
public class SqliteBulkUpsertProvider implements BulkUpsertProvider {
	@Override
	public boolean supports(final Dialect d) {
		return d instanceof dev.sqlapp.data.db.dialect.sqlite.Sqlite sqlite && sqlite.supportsUpsert();
	}

	@Override
	public BulkUpsertExecutor create(final Dialect d) {
		return new SqliteBulkUpsertExecutor(d);
	}

}
