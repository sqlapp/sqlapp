/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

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
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Reads OceanBase 4.3+ MySQL-mode materialized views from
 * {@code oceanbase.DBA_MVIEWS}.
 * <p>
 * Requires {@code SELECT} on {@code oceanbase.DBA_MVIEWS}. Without privileges
 * the reader logs a warning, skips materialized views and keeps reading the
 * rest of the schema.
 */
public class OceanBaseMySqlMaterializedViewReader extends MaterializedViewReader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase 4.3+ MySQL-mode dialect
	 */
	protected OceanBaseMySqlMaterializedViewReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Table> result = list();
		try {
			execute(connection, getSqlNodeCache().getString("materializedViews.sql"), context, new ResultSetNextHandler() {
				@Override
				public void handleResultSetNext(final ExResultSet rs) throws SQLException {
					result.add(createMaterializedView(rs));
				}
			});
		} catch (final RuntimeException error) {
			if (!OceanBaseMySqlCatalogAccess.isDenied(error)) {
				throw error;
			}
			logger.warn("OceanBase oceanbase.DBA_MVIEWS access denied; materialized views are skipped,"
					+ " the rest of the schema is read. Grant SELECT on oceanbase.DBA_MVIEWS to read them.");
			return list();
		}
		return result;
	}

	/**
	 * Creates a materialized view from a row of {@code materializedViews.sql}.
	 *
	 * @param rs a row of {@code materializedViews.sql}
	 * @return the materialized view
	 * @throws SQLException if reading the result set fails
	 */
	protected MaterializedView createMaterializedView(final ExResultSet rs) throws SQLException {
		final MaterializedView materializedView = createTable(getString(rs, TABLE_NAME));
		materializedView.setCatalogName(getString(rs, TABLE_CATALOG));
		materializedView.setSchemaName(getString(rs, TABLE_SCHEMA));
		materializedView.setStatement(getString(rs, "MVIEW_QUERY"));
		setSpecifics(rs, "REFRESH_METHOD", materializedView);
		setSpecifics(rs, "REFRESH_MODE", materializedView);
		setSpecifics(rs, "BUILD_MODE", materializedView);
		setSpecifics(rs, "REWRITE_ENABLED", materializedView);
		return materializedView;
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new OceanBaseMySqlColumnReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new dev.sqlapp.data.db.dialect.mysql.metadata.MySqlIndexReader(getDialect());
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}
