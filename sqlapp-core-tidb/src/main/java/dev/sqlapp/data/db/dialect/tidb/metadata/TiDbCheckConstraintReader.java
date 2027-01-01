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
 * reports no {@code ENFORCED} state. Exception to batched retrieval: one
 * {@code SHOW CREATE TABLE} per table with CHECKs supplies that missing state;
 * no supported bulk catalog exposes it. Tables without CHECKs cost no extra query.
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
		if (result.isEmpty()) return result;
		var tables = new java.util.LinkedHashMap<List<String>, List<CheckConstraint>>();
		for (var constraint : result) {
			tables.computeIfAbsent(List.of(constraint.getSchemaName(), constraint.getTableName()),
					key -> new ArrayList<>()).add(constraint);
		}
		try (var statement = connection.createStatement()) {
			for (var entry : tables.entrySet()) {
				String name = TiDbCheckConstraintDdl.quote(entry.getKey().get(0)) + "."
						+ TiDbCheckConstraintDdl.quote(entry.getKey().get(1));
				try (var rows = statement.executeQuery("SHOW CREATE TABLE " + name)) {
					if (!rows.next()) throw new SQLException("No SHOW CREATE TABLE result for " + name);
					String ddl = rows.getString(2);
					for (var constraint : entry.getValue()) {
						Boolean enforced = TiDbCheckConstraintDdl.enforced(ddl, constraint);
						if (enforced == null) throw new SQLException("TiDB CHECK definition changed while reading "
								+ name + ": " + constraint.getName());
						constraint.setEnforced(enforced);
					}
				}
			}
		} catch (SQLException failure) {
			throw new IllegalStateException("Failed to read TiDB CHECK enforcement with SHOW CREATE TABLE", failure);
		}
		return result;
	}
}
