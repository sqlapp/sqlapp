/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-firebird.
 */
package dev.sqlapp.data.db.dialect.firebird.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SchemaReader;

/** Firebird 5.0 catalog metadata reader. */
public class Firebird50CatalogReader extends Firebird40CatalogReader {

	public Firebird50CatalogReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new Firebird50SchemaReader(getDialect());
	}
}
