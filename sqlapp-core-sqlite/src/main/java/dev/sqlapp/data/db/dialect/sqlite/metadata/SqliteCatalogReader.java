/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-sqlite.
 */
package dev.sqlapp.data.db.dialect.sqlite.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcCatalogReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.SettingReader;

/** SQLite catalog reader. */
public class SqliteCatalogReader extends JdbcCatalogReader {
	public SqliteCatalogReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new SqliteSchemaReader(getDialect());
	}

	@Override
	protected SettingReader newSettingReader() {
		return new SqliteSettingReader(getDialect());
	}
}
