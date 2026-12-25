/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlCatalog800Reader;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.SettingReader;

/**
 * MySQL 8.0 catalog reader adjusted for TiDB.
 * <p>
 * TiDB has no {@code performance_schema.global_variables}, so settings are read
 * from {@code information_schema.GLOBAL_VARIABLES}, and no stored routines, so
 * no routine privileges are read.
 */
public class TiDbCatalogReader extends MySqlCatalog800Reader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDbCatalogReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new TiDbSchemaReader(getDialect());
	}

	@Override
	protected SettingReader newSettingReader() {
		return new TiDbSettingReader(getDialect());
	}

	@Override
	protected RoutinePrivilegeReader newRoutinePrivilegeReader() {
		return null;
	}
}
