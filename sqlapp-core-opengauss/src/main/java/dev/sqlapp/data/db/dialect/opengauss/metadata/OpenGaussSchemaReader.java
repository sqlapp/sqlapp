/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres92SchemaReader;
import dev.sqlapp.data.db.metadata.FunctionReader;
import dev.sqlapp.data.db.metadata.MviewReader;
import dev.sqlapp.data.db.metadata.SynonymReader;
import dev.sqlapp.data.db.metadata.TableReader;

/**
 * openGauss schema reader: the PostgreSQL 9.2 readers with openGauss tables
 * and materialized views.
 */
public class OpenGaussSchemaReader extends Postgres92SchemaReader {
	public OpenGaussSchemaReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected TableReader newTableReader() {
		return new OpenGaussTableReader(this.getDialect());
	}

	@Override
	protected MviewReader newMviewReader() {
		return new OpenGaussMviewReader(this.getDialect());
	}

	@Override
	protected FunctionReader newFunctionReader() {
		return new OpenGaussFunctionReader(this.getDialect());
	}

	@Override
	protected SynonymReader newSynonymReader() {
		return new OpenGaussSynonymReader(this.getDialect());
	}
}
