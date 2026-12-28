/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresTypeColumnReader;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresTypeReader;
import dev.sqlapp.data.db.metadata.TypeColumnReader;

/**
 * Reads openGauss composite types. Their attributes are read with the openGauss
 * {@code columns.sql}, which a {@code B} database can also run.
 */
public class OpenGaussTypeReader extends PostgresTypeReader {
	public OpenGaussTypeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected TypeColumnReader newColumnFactory() {
		return new PostgresTypeColumnReader(this.getDialect()) {
		};
	}
}
