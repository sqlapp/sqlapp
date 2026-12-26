/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlSettingReader;

/**
 * Reads tenant variables from {@code information_schema.GLOBAL_VARIABLES}
 * (the MySQL {@code settings.sql}); OceanBase has no
 * {@code performance_schema.global_variables}.
 */
public class OceanBaseMySqlSettingReader extends MySqlSettingReader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	protected OceanBaseMySqlSettingReader(final Dialect dialect) {
		super(dialect);
	}
}
