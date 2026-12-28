/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresViewColumnReader;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresViewReader;
import dev.sqlapp.data.db.metadata.ColumnReader;

/**
 * Reads openGauss views. Their columns are read with the openGauss column
 * queries, which a {@code B} database can also run.
 */
public class OpenGaussViewReader extends PostgresViewReader {
	public OpenGaussViewReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected ColumnReader newColumnReader() {
		if (getDialect() instanceof OpenGaussB) {
			return new OpenGaussBColumnReader(this.getDialect()) {
				@Override
				protected String[] getType() {
					return new String[] { "v" };
				}
			};
		}
		return new PostgresViewColumnReader(this.getDialect()) {
		};
	}
}
