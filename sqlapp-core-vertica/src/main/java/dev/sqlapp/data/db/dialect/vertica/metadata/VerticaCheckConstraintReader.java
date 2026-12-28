/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-virtica.
 */
package dev.sqlapp.data.db.dialect.vertica.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.CheckConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.QuadKeyMap;

/** Reads the CHECK metadata exposed by Vertica constraint_columns. */
public class VerticaCheckConstraintReader extends CheckConstraintReader {
	public VerticaCheckConstraintReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<CheckConstraint> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNodeCache().getString(
				getDialect() instanceof dev.sqlapp.data.db.dialect.vertica.Vertica72 ? "checkConstraints72.sql"
						: "checkConstraints.sql");
		QuadKeyMap<String, String, String, String, CheckConstraint> map = CommonUtils.quadKeyMap();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				String schemaName = getString(rs, TABLE_SCHEMA);
				String tableName = getString(rs, TABLE_NAME);
				String name = getString(rs, CONSTRAINT_NAME);
				CheckConstraint constraint = map.get(null, schemaName, tableName, name);
				if (constraint == null) {
					constraint = new CheckConstraint(name, getString(rs, "PREDICATE"));
					constraint.setSchemaName(schemaName);
					constraint.setTableName(tableName);
					constraint.setEnforced(getBoolean(rs, "IS_ENABLED"));
					constraint.setRemarks(getString(rs, "REMARKS"));
					map.put(null, schemaName, tableName, name, constraint);
				}
			}
		});
		return map.toList();
	}
}
