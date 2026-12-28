/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcTableReader;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.db.metadata.UniqueConstraintReader;
import dev.sqlapp.data.db.metadata.IndexReader;

public class PhoenixTableReader extends JdbcTableReader {
	public PhoenixTableReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected java.util.List<dev.sqlapp.data.schemas.Table> doGetAll(java.sql.Connection connection,
			dev.sqlapp.data.parameter.ParametersContext context, dev.sqlapp.data.schemas.ProductVersionInfo version) {
		return PhoenixJdbcHeaders.read(connection,
				dev.sqlapp.util.CommonUtils.coalesce(getCatalogName(context), getCatalogName()),
				dev.sqlapp.util.CommonUtils.coalesce(getSchemaName(context), getSchemaName()),
				dev.sqlapp.util.CommonUtils.coalesce(getObjectName(context), getObjectName()), false,
				getReaderOptions(), version);
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new PhoenixColumnReader(getDialect());
	}

	@Override
	protected UniqueConstraintReader newUniqueConstraintReader() {
		return new PhoenixPrimaryKeyReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new PhoenixIndexReader(getDialect());
	}
}
