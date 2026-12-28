/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.edb.oracle.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres180CatalogReader;
import dev.sqlapp.data.db.metadata.SchemaReader;

/** Keeps the PostgreSQL 18 catalog boundary with EPAS routine handling. */
public class EdbOracle18CatalogReader extends Postgres180CatalogReader {
	public EdbOracle18CatalogReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new EdbOracle18SchemaReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.PublicSynonymReader newPublicSynonymReader() {
		return new EdbOraclePublicSynonymReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.PublicDbLinkReader newPublicDbLinkReader() {
		return new EdbOraclePublicDbLinkReader(getDialect());
	}

}
