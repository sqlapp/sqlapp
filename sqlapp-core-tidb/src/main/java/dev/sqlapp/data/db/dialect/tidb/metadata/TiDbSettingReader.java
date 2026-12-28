/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlSettingReader;

/**
 * Reads global variables from {@code information_schema.GLOBAL_VARIABLES} (the
 * MySQL {@code settings.sql}); TiDB has no
 * {@code performance_schema.global_variables}.
 */
public class TiDbSettingReader extends MySqlSettingReader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect TiDB dialect
	 */
	protected TiDbSettingReader(final Dialect dialect) {
		super(dialect);
	}
}
