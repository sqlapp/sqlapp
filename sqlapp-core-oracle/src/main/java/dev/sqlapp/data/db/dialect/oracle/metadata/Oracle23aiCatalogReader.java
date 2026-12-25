/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-oracle.
 */
package dev.sqlapp.data.db.dialect.oracle.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SchemaReader;

public class Oracle23aiCatalogReader extends Oracle12cCatalogReader {

	public Oracle23aiCatalogReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new Oracle23aiSchemaReader(getDialect());
	}
}
