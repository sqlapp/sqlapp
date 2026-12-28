/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.cockroach.CockroachDB;
import dev.sqlapp.jdbc.bulk.*;

public class CockroachBulkUpsertProvider implements BulkUpsertProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof CockroachDB;
	}

	@Override
	public BulkUpsertExecutor create(Dialect dialect) {
		return new CockroachBulkUpsertExecutor(dialect);
	}
}
