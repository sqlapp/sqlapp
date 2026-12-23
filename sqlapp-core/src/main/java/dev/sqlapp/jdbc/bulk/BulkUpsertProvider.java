/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.bulk;

import dev.sqlapp.data.db.dialect.Dialect;

/** Service-provider contract for database-specific bulk upserts. */
public interface BulkUpsertProvider {
	boolean supports(Dialect dialect);

	BulkUpsertExecutor create(Dialect dialect);
}
