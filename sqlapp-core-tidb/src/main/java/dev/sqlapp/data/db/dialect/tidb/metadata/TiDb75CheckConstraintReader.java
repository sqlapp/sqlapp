/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.CheckConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Reads CHECK constraints on TiDB 7.5, which has no
 * {@code information_schema.TIDB_CHECK_CONSTRAINTS}. Its
 * {@code CHECK_CONSTRAINTS} has no table name, TiDB does not list CHECK
 * constraints in {@code TABLE_CONSTRAINTS}, and a constraint name may repeat
 * in a schema, so the table of a constraint cannot be found with a catalog
 * query.
 * <p>
 * Exception to the batched metadata rule: when a schema has CHECK constraints,
 * this reader runs {@code SHOW CREATE TABLE} once for each base table of that
 * schema and assigns a constraint to the table whose DDL contains
 * {@code CONSTRAINT `name` CHECK (clause)} exactly. Schemas without CHECK
 * constraints cost one catalog query and no per-table statement.
 * </p>
 */
public class TiDb75CheckConstraintReader extends CheckConstraintReader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDb75CheckConstraintReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<CheckConstraint> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final Map<String, List<CheckConstraint>> checks = new LinkedHashMap<>();
		execute(connection, getSqlNodeCache().getString("checkConstraints75.sql"), context,
				new ResultSetNextHandler() {
					@Override
					public void handleResultSetNext(final ExResultSet rs) throws SQLException {
						final CheckConstraint constraint = new CheckConstraint(getString(rs, CONSTRAINT_NAME),
								getString(rs, "CHECK_CLAUSE"));
						constraint.setCatalogName(getString(rs, "CONSTRAINT_CATALOG"));
						constraint.setSchemaName(getString(rs, "CONSTRAINT_SCHEMA"));
						checks.computeIfAbsent(constraint.getSchemaName(), k -> new ArrayList<>()).add(constraint);
					}
				});
		final List<CheckConstraint> result = new ArrayList<>();
		if (checks.isEmpty()) {
			return result;
		}
		final List<String[]> tables = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("checkConstraintTables75.sql"), context,
				new ResultSetNextHandler() {
					@Override
					public void handleResultSetNext(final ExResultSet rs) throws SQLException {
						final String schema = getString(rs, "TABLE_SCHEMA");
						if (checks.containsKey(schema)) {
							tables.add(new String[] { schema, getString(rs, TABLE_NAME) });
						}
					}
				});
		try (var statement = connection.createStatement()) {
			for (final String[] table : tables) {
				final String ddl;
				try (var rows = statement.executeQuery("SHOW CREATE TABLE " + quote(table[0]) + "." + quote(table[1]))) {
					if (!rows.next()) {
						throw new SQLException("No SHOW CREATE TABLE result for " + table[0] + "." + table[1]);
					}
					ddl = rows.getString(2);
				}
				for (final CheckConstraint check : checks.get(table[0])) {
					Boolean enforced = TiDbCheckConstraintDdl.enforced(ddl, check);
					if (enforced != null) {
						final CheckConstraint constraint = check.clone();
						constraint.setTableName(table[1]);
						constraint.setEnforced(enforced);
						result.add(constraint);
					}
				}
			}
		} catch (final SQLException e) {
			throw new IllegalStateException("Failed to read TiDB 7.5 CHECK constraints with SHOW CREATE TABLE", e);
		}
		return result;
	}

	private static String quote(final String name) {
		return "`" + name.replace("`", "``") + "`";
	}
}
