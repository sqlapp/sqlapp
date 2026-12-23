/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcCatalogReader;
import dev.sqlapp.data.db.metadata.SchemaReader;

public class PhoenixCatalogReader extends JdbcCatalogReader {
	public PhoenixCatalogReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new PhoenixSchemaReader(getDialect());
	}
}
