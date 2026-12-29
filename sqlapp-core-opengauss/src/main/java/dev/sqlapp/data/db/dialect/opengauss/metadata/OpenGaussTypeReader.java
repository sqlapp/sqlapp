/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresTypeColumnReader;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresTypeReader;
import dev.sqlapp.data.db.metadata.TypeColumnReader;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Reads openGauss composite types. Their attributes are read with the openGauss
 * {@code columns.sql}, which a {@code B} database can also run.
 */
public class OpenGaussTypeReader extends PostgresTypeReader {
	public OpenGaussTypeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlNode getSqlSqlNode(final ProductVersionInfo productVersionInfo) {
		// dolphin's planner fails when a complete definition combines named/array
		// attributes. Read the inventory separately and recreate from the existing
		// batched attribute reader, including its explicit collation metadata.
		return getDialect() instanceof OpenGaussB ? getSqlNodeCache().getString("typesB.sql")
				: super.getSqlSqlNode(productVersionInfo);
	}

	@Override
	protected TypeColumnReader newColumnFactory() {
		return new PostgresTypeColumnReader(this.getDialect()) {
		};
	}
}
