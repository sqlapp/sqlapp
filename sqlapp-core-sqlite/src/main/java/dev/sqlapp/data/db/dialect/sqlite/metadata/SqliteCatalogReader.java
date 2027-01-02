/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-sqlite.
 */
package dev.sqlapp.data.db.dialect.sqlite.metadata;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcCatalogReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.SettingReader;

/** SQLite catalog reader. */
public class SqliteCatalogReader extends JdbcCatalogReader {
	public SqliteCatalogReader(final Dialect dialect) {
		super(dialect);
	}

	/**
	 * One catalog without a name holds the databases of the connection. SQLite has no
	 * catalogs, so the driver reports none.
	 */
	@Override
	protected List<Catalog> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		return new ArrayList<>(List.of(new Catalog()));
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new SqliteSchemaReader(getDialect());
	}

	@Override
	protected SettingReader newSettingReader() {
		return new SqliteSettingReader(getDialect());
	}
}
