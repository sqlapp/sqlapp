/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.CheckConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Reads TiDB 7.6 and later check constraints from
 * {@code information_schema.TIDB_CHECK_CONSTRAINTS}. TiDB does not list CHECK
 * constraints in {@code TABLE_CONSTRAINTS}, which the MySQL reader joins, and
 * reports no {@code ENFORCED} state.
 */
public class TiDbCheckConstraintReader extends CheckConstraintReader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDbCheckConstraintReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<CheckConstraint> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<CheckConstraint> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("checkConstraints.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final CheckConstraint constraint = new CheckConstraint(getString(rs, CONSTRAINT_NAME),
						getString(rs, "CHECK_CLAUSE"));
				constraint.setCatalogName(getString(rs, "CONSTRAINT_CATALOG"));
				constraint.setSchemaName(getString(rs, "CONSTRAINT_SCHEMA"));
				constraint.setTableName(getString(rs, TABLE_NAME));
				result.add(constraint);
			}
		});
		return result;
	}
}
