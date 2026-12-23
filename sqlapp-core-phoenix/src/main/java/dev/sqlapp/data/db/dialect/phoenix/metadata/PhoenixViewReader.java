/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcViewReader;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.db.metadata.IndexReader;

/** Retains the JDBC view path while using Phoenix-specific column metadata. */
public class PhoenixViewReader extends JdbcViewReader {
	public PhoenixViewReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected java.util.List<dev.sqlapp.data.schemas.Table> doGetAll(java.sql.Connection connection,
			dev.sqlapp.data.parameter.ParametersContext context, dev.sqlapp.data.schemas.ProductVersionInfo version) {
		return PhoenixJdbcHeaders.read(connection,
				dev.sqlapp.util.CommonUtils.coalesce(getCatalogName(context), getCatalogName()),
				dev.sqlapp.util.CommonUtils.coalesce(getSchemaName(context), getSchemaName()),
				dev.sqlapp.util.CommonUtils.coalesce(getObjectName(context), getObjectName()), true,
				getReaderOptions());
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new PhoenixColumnReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new PhoenixIndexReader(getDialect());
	}
}
