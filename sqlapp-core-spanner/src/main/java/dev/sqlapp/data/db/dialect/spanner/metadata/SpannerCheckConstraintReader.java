/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-spanner.
 */
package dev.sqlapp.data.db.dialect.spanner.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.Arrays;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.CheckConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Cloud Spanner CHECK constraint metadata reader. */
public class SpannerCheckConstraintReader extends CheckConstraintReader {
	public SpannerCheckConstraintReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<CheckConstraint> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<CheckConstraint> result = list();
		final Set<List<String>> identities = new HashSet<>();
		execute(connection, getSqlNode(productVersionInfo), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final CheckConstraint constraint = new CheckConstraint(getString(rs, CONSTRAINT_NAME),
						getString(rs, "check_clause"));
				constraint.setDialect(getDialect());
				constraint.setCatalogName(getString(rs, TABLE_CATALOG));
				constraint.setSchemaName(getString(rs, TABLE_SCHEMA));
				constraint.setTableName(getString(rs, TABLE_NAME));
				setSpecifics(rs, "spanner_state", constraint);
				if (constraint.getName() == null || constraint.getName().isBlank() || constraint.getTableName() == null
						|| constraint.getTableName().isBlank() || constraint.getExpression() == null
						|| constraint.getExpression().isBlank()) {
					throw new IllegalArgumentException("Spanner CHECK metadata requires a name, table and expression");
				}
				if (!identities.add(
						Arrays.asList(constraint.getCatalogName(), constraint.getSchemaName(), constraint.getName()))) {
					throw new IllegalArgumentException("Duplicate Spanner CHECK metadata: " + constraint.getName());
				}
				result.add(constraint);
			}
		});
		return result;
	}

	protected SqlNode getSqlNode(final ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("checkConstraints.sql");
	}
}
