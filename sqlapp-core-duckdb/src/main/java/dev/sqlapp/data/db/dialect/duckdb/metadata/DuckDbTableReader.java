/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-duckdb.
 */
package dev.sqlapp.data.db.dialect.duckdb.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.CheckConstraintReader;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.db.metadata.ExcludeConstraintReader;
import dev.sqlapp.data.db.metadata.ForeignKeyConstraintReader;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.db.metadata.UniqueConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Statistics;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Reads DuckDB base tables from {@code duckdb_tables()}.
 */
public class DuckDbTableReader extends TableReader {

	protected DuckDbTableReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final SqlNode node = getSqlNodeCache().getString("tables.sql");
		final List<Table> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final Table table = createTable(getString(rs, TABLE_NAME));
				table.setCatalogName(getString(rs, TABLE_CATALOG));
				table.setSchemaName(getString(rs, TABLE_SCHEMA));
				table.setRemarks(getString(rs, REMARKS));
				Statistics.ROWS.setValue(rs, "estimated_size", table);
				result.add(table);
			}
		});
		return result;
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new DuckDbColumnReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new DuckDbIndexReader(getDialect());
	}

	@Override
	protected UniqueConstraintReader newUniqueConstraintReader() {
		return new DuckDbUniqueConstraintReader(getDialect());
	}

	@Override
	protected CheckConstraintReader newCheckConstraintReader() {
		return new DuckDbCheckConstraintReader(getDialect());
	}

	@Override
	protected ForeignKeyConstraintReader newForeignKeyConstraintReader() {
		return new DuckDbForeignKeyConstraintReader(getDialect());
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
