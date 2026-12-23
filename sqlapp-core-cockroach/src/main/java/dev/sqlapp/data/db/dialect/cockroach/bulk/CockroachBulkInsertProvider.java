/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.cockroach.CockroachDB;
import dev.sqlapp.jdbc.bulk.*;

public class CockroachBulkInsertProvider implements BulkInsertProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof CockroachDB;
	}

	@Override
	public BulkInsertExecutor create(Dialect dialect) {
		return new CockroachBulkInsertExecutor(dialect);
	}
}
