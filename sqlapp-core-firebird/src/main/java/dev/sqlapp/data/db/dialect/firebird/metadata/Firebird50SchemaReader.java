/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-firebird.
 */
package dev.sqlapp.data.db.dialect.firebird.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TableReader;

/** Firebird 5.0 schema metadata reader. */
public class Firebird50SchemaReader extends Firebird40SchemaReader {

	protected Firebird50SchemaReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected TableReader newTableReader() {
		return new Firebird50TableReader(getDialect());
	}
}
