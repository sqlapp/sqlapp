/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.alloydb.metadata;

import dev.sqlapp.data.db.dialect.Dialect;

/** PostgreSQL 17 retains the PostgreSQL 16 metadata catalog baseline. */
public class AlloyDB17CatalogReader extends AlloyDB16CatalogReader {
	public AlloyDB17CatalogReader(Dialect dialect) {
		super(dialect);
	}
}
