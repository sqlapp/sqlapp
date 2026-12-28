/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.aurora.mysql.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.aurora.mysql.AuroraMySQL;
import dev.sqlapp.data.db.dialect.mysql.bulk.MySqlBulkUpsertProvider;

/** Reuses MySQL execution with Aurora identity. */
public class AuroraMySqlBulkUpsertProvider extends MySqlBulkUpsertProvider {
	/** Creates the Aurora provider using MySQL execution. */
	public AuroraMySqlBulkUpsertProvider() {
	}

	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof AuroraMySQL;
	}
}
