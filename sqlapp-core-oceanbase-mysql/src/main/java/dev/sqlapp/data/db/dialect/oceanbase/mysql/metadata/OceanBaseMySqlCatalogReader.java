/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlCatalog800Reader;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlRoutinePrivilegeReader;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlSchemaPrivilegeReader;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.SettingReader;

/**
 * MySQL 8.0 catalog reader adjusted for OceanBase MySQL mode.
 * <p>
 * OceanBase has no {@code performance_schema.global_variables}, so settings are
 * read from {@code information_schema.GLOBAL_VARIABLES}. Trigger bodies are
 * read by {@link OceanBaseMySqlTriggerReader}.
 */
public class OceanBaseMySqlCatalogReader extends MySqlCatalog800Reader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	public OceanBaseMySqlCatalogReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public MySqlSchemaPrivilegeReader getSchemaPrivilegeReader() {
		final MySqlSchemaPrivilegeReader reader = new MySqlSchemaPrivilegeReader(getDialect());
		setReaderParameter(reader);
		return reader;
	}

	@Override
	protected RoutinePrivilegeReader newRoutinePrivilegeReader() {
		return new MySqlRoutinePrivilegeReader(getDialect()) {
		};
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new OceanBaseMySqlSchemaReader(getDialect());
	}

	@Override
	protected SettingReader newSettingReader() {
		return new OceanBaseMySqlSettingReader(getDialect());
	}
}
