/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres92CatalogReader;
import dev.sqlapp.data.db.metadata.SchemaReader;

/**
 * openGauss catalog reader.
 */
public class OpenGaussCatalogReader extends Postgres92CatalogReader {
	public OpenGaussCatalogReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new OpenGaussSchemaReader(this.getDialect());
	}
}
