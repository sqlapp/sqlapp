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
import dev.sqlapp.data.db.metadata.MviewReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Mview;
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
public class OceanBaseMySqlMviewReader extends MviewReader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase 4.3+ MySQL-mode dialect
	 */
	protected OceanBaseMySqlMviewReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Table> result = list();
		try {
			execute(connection, getSqlNodeCache().getString("mviews.sql"), context, new ResultSetNextHandler() {
				@Override
				public void handleResultSetNext(final ExResultSet rs) throws SQLException {
					result.add(createMview(rs));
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
	 * Creates a materialized view from a row of {@code mviews.sql}.
	 *
	 * @param rs a row of {@code mviews.sql}
	 * @return the materialized view
	 * @throws SQLException if reading the result set fails
	 */
	protected Mview createMview(final ExResultSet rs) throws SQLException {
		final Mview mview = createTable(getString(rs, TABLE_NAME));
		mview.setCatalogName(getString(rs, TABLE_CATALOG));
		mview.setSchemaName(getString(rs, TABLE_SCHEMA));
		mview.setStatement(getString(rs, "MVIEW_QUERY"));
		setSpecifics(rs, "REFRESH_METHOD", mview);
		setSpecifics(rs, "REFRESH_MODE", mview);
		setSpecifics(rs, "BUILD_MODE", mview);
		setSpecifics(rs, "REWRITE_ENABLED", mview);
		return mview;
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
