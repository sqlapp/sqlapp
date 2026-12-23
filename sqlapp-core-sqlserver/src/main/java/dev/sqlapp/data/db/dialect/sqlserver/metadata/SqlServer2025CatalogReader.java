/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.SchemaReader;

/** SQL Server 2025 catalog metadata reader. */
public class SqlServer2025CatalogReader extends SqlServer2022CatalogReader {

	public SqlServer2025CatalogReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new SqlServer2025SchemaReader(getDialect());
	}
}
