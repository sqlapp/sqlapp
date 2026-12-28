/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.bulk.MySqlBulkUpsertExecutor;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.util.CommonUtils;

/**
 * The MySQL staging-table upsert for TiDB. TiDB has no
 * {@code CREATE TABLE ... SELECT}, so the temporary staging table is declared
 * with the column types of the target, read in one catalog query.
 */
public class TiDbBulkUpsertExecutor extends MySqlBulkUpsertExecutor {
	private static final String COLUMNS_SQL = "SELECT COLUMN_NAME, COLUMN_TYPE, COLLATION_NAME"
			+ " FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = COALESCE(?, DATABASE()) AND TABLE_NAME = ?";

	/**
	 * Creates the executor.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDbBulkUpsertExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected java.util.OptionalLong loadDirect(final Connection connection, final Table staging,
			final dev.sqlapp.jdbc.bulk.BulkOption option) throws SQLException {
		// LOAD DATA can commit the caller's transaction on TiDB 7.5, even for
		// local temporary tables. Keep staging inside the existing transaction.
		return java.util.OptionalLong.empty();
	}

	@Override
	protected String createStagingSql(final Connection connection, final Table table, final String staging,
			final String target, final List<Column> columns, final BulkUpsertOption option) throws SQLException {
		final String schema = !CommonUtils.isEmpty(table.getSchemaName()) ? table.getSchemaName()
				: table.getCatalogName();
		final Map<String, String> definitions = new HashMap<>();
		try (var statement = connection.prepareStatement(COLUMNS_SQL)) {
			statement.setString(1, CommonUtils.isEmpty(schema) ? null : schema);
			statement.setString(2, table.getName());
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					final String collation = rows.getString(3);
					definitions.put(rows.getString(1).toLowerCase(Locale.ROOT),
							rows.getString(2) + (collation == null ? "" : " COLLATE " + collation));
				}
			}
		}
		if (definitions.isEmpty()) {
			throw new SQLException("Cannot read the columns of the bulk upsert target " + target);
		}
		final StringBuilder sql = new StringBuilder("CREATE TEMPORARY TABLE ").append(staging).append(" (");
		String separator = "";
		if (option.isInsertWhenNotMatched()) {
			sql.append(dialect.quote(marker(columns))).append(" TINYINT NOT NULL DEFAULT 0");
			separator = ", ";
		}
		for (final Column column : columns) {
			final String definition = definitions.get(column.getName().toLowerCase(Locale.ROOT));
			if (definition == null) {
				throw new SQLException("The bulk upsert target " + target + " has no column " + column.getName());
			}
			sql.append(separator).append(dialect.quote(column.getName())).append(' ').append(definition);
			separator = ", ";
		}
		return sql.append(')').toString();
	}
}
