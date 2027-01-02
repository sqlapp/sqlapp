/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mdb.
 */
package dev.sqlapp.data.db.dialect.mdb.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcSchemaReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.ViewReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Schema;

/**
 * Represents an Access database, which has no JDBC schema hierarchy, as one
 * schema.
 */
public class MdbSchemaReader extends JdbcSchemaReader {

	public MdbSchemaReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Schema> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		return list(new Schema(""));
	}

	@Override
	protected ViewReader newViewReader() {
		return new MdbViewReader(this.getDialect());
	}

	@Override
	protected TableReader newTableReader() {
		return new MdbTableReader(this.getDialect());
	}
}
