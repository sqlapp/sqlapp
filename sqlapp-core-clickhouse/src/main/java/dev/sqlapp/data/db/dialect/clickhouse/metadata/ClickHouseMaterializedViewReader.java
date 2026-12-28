/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-clickhouse.
 */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.db.metadata.ExcludeConstraintReader;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.db.metadata.MaterializedViewReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** ClickHouse 24.8+ metadata reader. Complete object DDL is authoritative. */
public class ClickHouseMaterializedViewReader extends MaterializedViewReader {

	protected ClickHouseMaterializedViewReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final SqlNode node = getSqlNodeCache().getString("materializedViews.sql");
		final List<Table> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final Table view = createTable(getString(rs, TABLE_NAME));

				view.setSchemaName(getString(rs, TABLE_SCHEMA));
				view.setRemarks(getString(rs, REMARKS));
				final String sql = getString(rs, "view_sql");
				if (sql == null || sql.isBlank()) {
					throw new SQLException("ClickHouse view definition is unavailable: " + view.getName());
				}
				view.setDefinition(stripTerminator(sql));
				result.add(view);
			}
		});
		return result;
	}

	static String stripTerminator(final String sql) {
		String text = sql.strip();
		while (text.endsWith(";")) {
			text = text.substring(0, text.length() - 1).strip();
		}
		return text;
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new ClickHouseColumnReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return null;
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
