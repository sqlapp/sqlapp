/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.alloydb.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.alloydb.AlloyDB;
import dev.sqlapp.data.db.dialect.postgres.bulk.PostgresBulkUpsertProvider;

/** Reuses PostgreSQL execution with AlloyDB product identity. */
public class AlloyDBBulkUpsertProvider extends PostgresBulkUpsertProvider {
	/** Creates the AlloyDB provider. */
	public AlloyDBBulkUpsertProvider() {
	}

	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof AlloyDB;
	}
}
