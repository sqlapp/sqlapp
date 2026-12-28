/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.edb.oracle.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.edb.oracle.EdbOracle;
import dev.sqlapp.data.db.dialect.postgres.bulk.PostgresBulkInsertProvider;

/** Reuses PostgreSQL execution for the Advanced Server baseline. */
public class EdbOracleBulkInsertProvider extends PostgresBulkInsertProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof EdbOracle;
	}
}
