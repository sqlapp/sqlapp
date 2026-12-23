/*
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 */
package dev.sqlapp.data.db.dialect.sqlserver.metadata;

import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** SQL Server 2022 table metadata reader. */
public class SqlServer2022TableReader extends SqlServer2019TableReader {

	protected SqlServer2022TableReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlNode getSqlSqlNode(final ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("tables2022.sql");
	}

	@Override
	protected dev.sqlapp.data.db.metadata.IndexReader newIndexReader() {
		return new SqlServer2022IndexReader(this.getDialect());
	}

	@Override
	protected Table createTable(final ExResultSet rs) throws SQLException {
		final Table table = super.createTable(rs);
		setSpecifics(rs, "ledger_type", table);
		setSpecifics(rs, "ledger_view_id", table);
		return table;
	}
}
