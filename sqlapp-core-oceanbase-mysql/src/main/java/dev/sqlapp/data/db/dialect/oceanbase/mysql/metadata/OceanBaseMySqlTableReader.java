/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlTable800Reader;
import dev.sqlapp.data.db.metadata.ColumnReader;

/** MySQL 8.0 table reader with OceanBase column defaults. */
public class OceanBaseMySqlTableReader extends MySqlTable800Reader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	protected OceanBaseMySqlTableReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new OceanBaseMySqlColumnReader(getDialect());
	}
}
