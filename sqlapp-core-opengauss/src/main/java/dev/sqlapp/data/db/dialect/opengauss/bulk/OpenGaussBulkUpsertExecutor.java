/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.bulk.PostgresBulkUpsertExecutor;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkUpsertPlan;

/**
 * openGauss bulk upsert. Rows are copied into a temporary staging table as on
 * PostgreSQL, then applied with {@code MERGE INTO ... ON (key)}. openGauss has
 * no {@code INSERT ... ON CONFLICT}, and its {@code ON DUPLICATE KEY UPDATE}
 * reacts to every unique key of the target rather than to the requested key,
 * so it is not used.
 * <p>
 * Unlike {@code ON CONFLICT}, MERGE does not wait for a concurrent insert of
 * the same key: a row inserted by another transaction after the MERGE started
 * makes the insert fail with a unique violation instead of being updated.
 */
public class OpenGaussBulkUpsertExecutor extends PostgresBulkUpsertExecutor {
	public OpenGaussBulkUpsertExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected long apply(final Connection connection, final Table table, final String target, final String staging,
			final BulkUpsertPlan plan) throws SQLException {
		final boolean update = plan.getOption().isUpdateWhenMatched() && !plan.getUpdateColumns().isEmpty();
		final boolean insert = plan.getOption().isInsertWhenNotMatched();
		try (var statement = connection.createStatement()) {
			return statement.executeUpdate(mergeSql(target, staging, plan.getKeyColumns(), plan.getStagingColumns(),
					update ? plan.getUpdateColumns() : List.of(), insert));
		}
	}

	/**
	 * Builds the MERGE statement.
	 *
	 * @param target         the qualified target name
	 * @param staging        the staging table name
	 * @param keys           the matching key columns
	 * @param stagingColumns the columns that the staging table holds
	 * @param updateColumns  the columns to update on a match, empty for none
	 * @param insert         whether rows without a match are inserted
	 * @return the statement
	 */
	String mergeSql(final String target, final String staging, final List<Column> keys,
			final List<Column> stagingColumns, final List<Column> updateColumns, final boolean insert) {
		final StringBuilder sql = new StringBuilder("MERGE INTO ").append(target).append(" AS target USING ")
				.append(staging).append(" AS source ON (");
		for (int i = 0; i < keys.size(); i++) {
			if (i > 0) {
				sql.append(" AND ");
			}
			final String name = quote(keys.get(i));
			sql.append("target.").append(name).append(" = source.").append(name);
		}
		sql.append(')');
		if (!updateColumns.isEmpty()) {
			sql.append(" WHEN MATCHED THEN UPDATE SET ");
			for (int i = 0; i < updateColumns.size(); i++) {
				if (i > 0) {
					sql.append(", ");
				}
				final String name = quote(updateColumns.get(i));
				sql.append(name).append(" = source.").append(name);
			}
		}
		if (insert) {
			sql.append(" WHEN NOT MATCHED THEN INSERT (");
			for (int i = 0; i < stagingColumns.size(); i++) {
				sql.append(i > 0 ? ", " : "").append(quote(stagingColumns.get(i)));
			}
			sql.append(") VALUES (");
			for (int i = 0; i < stagingColumns.size(); i++) {
				sql.append(i > 0 ? ", " : "").append("source.").append(quote(stagingColumns.get(i)));
			}
			sql.append(')');
		}
		return sql.toString();
	}

	private String quote(final Column column) {
		return dialect.quote(column.getName());
	}
}
