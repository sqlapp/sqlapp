/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.oracle.bulk;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.jdbc.bulk.AbstractStagingBulkUpsertExecutor;
import com.sqlapp.jdbc.bulk.BulkOption;
import com.sqlapp.jdbc.bulk.BulkUpsertOption;
import com.sqlapp.jdbc.bulk.BulkUpsertPlan;
import com.sqlapp.util.CommonUtils;

/** Oracle bulk upsert using JDBC batching, a global temp table and MERGE. */
public class OracleBulkUpsertExecutor extends AbstractStagingBulkUpsertExecutor {
	public OracleBulkUpsertExecutor(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsCallerTransactionAtomicity() {
		return false;
	}

	/** Creating and dropping the global temporary table commits. */
	@Override
	protected boolean managesTransaction(final BulkUpsertOption option) {
		return false;
	}

	@Override
	protected boolean supportsExistingStagingTable() {
		return true;
	}

	@Override
	protected void verifyExistingStaging(final Connection connection, final String target, final String staging)
			throws SQLException {
		if (tableId(connection, target) == tableId(connection, staging)) {
			throw new SQLException("The staging table " + staging + " is the target " + target + " itself");
		}
	}

	/** Object number of a local table, with synonyms resolved. */
	private static long tableId(final Connection connection, final String name) throws SQLException {
		try (var statement = connection.prepareCall("{call DBMS_UTILITY.NAME_RESOLVE(?, 0, ?, ?, ?, ?, ?, ?)}")) {
			statement.setString(1, name);
			for (int i = 2; i <= 5; i++) {
				statement.registerOutParameter(i, java.sql.Types.VARCHAR);
			}
			statement.registerOutParameter(6, java.sql.Types.NUMERIC);
			statement.registerOutParameter(7, java.sql.Types.NUMERIC);
			statement.execute();
			// 2 is a table. A view or a remote table can show the rows of another one.
			if (statement.getString(5) != null || statement.getInt(6) != 2) {
				throw new SQLException(name + " must be a local table, not a view or a remote table, to import with an"
						+ " existing staging table");
			}
			return statement.getLong(7);
		}
	}

	@Override
	protected String createStagingSql(final String staging, final String target, final List<Column> columns,
			final BulkUpsertOption option) {
		return "CREATE GLOBAL TEMPORARY TABLE " + staging + " ON COMMIT PRESERVE ROWS AS SELECT "
				+ columnList(columns, null) + " FROM " + target + " WHERE 1 = 0";
	}

	@Override
	protected List<String> dropStagingSql(final String staging) {
		return List.of("TRUNCATE TABLE " + staging, "DROP TABLE " + staging);
	}

	@Override
	protected long apply(final Connection connection, final Table table, final String target, final String staging,
			final BulkUpsertPlan plan) throws SQLException {
		try (var statement = connection.createStatement()) {
			return statement.executeUpdate(createMergeSql(target, staging, plan.getKeyColumns(), plan.getStagingColumns(),
					plan.getUpdateColumns(), plan.getOption()));
		}
	}

	private String createMergeSql(final String targetName, final String stagingName, final List<Column> keys,
			final List<Column> stagingColumns, final List<Column> updates, final BulkUpsertOption options) {
		final StringBuilder sql = new StringBuilder("MERGE INTO ").append(targetName).append(" target USING ")
				.append(stagingName).append(" source ON (");
		appendMatch(sql, keys);
		sql.append(')');
		if (options.isUpdateWhenMatched() && !updates.isEmpty()) {
			sql.append(" WHEN MATCHED THEN UPDATE SET ");
			for (int i = 0; i < updates.size(); i++) {
				if (i > 0) {
					sql.append(", ");
				}
				final String name = quote(updates.get(i).getName());
				sql.append("target.").append(name).append(" = source.").append(name);
			}
		}
		if (options.isInsertWhenNotMatched()) {
			sql.append(" WHEN NOT MATCHED THEN INSERT (").append(columnList(stagingColumns, null)).append(") VALUES (")
					.append(columnList(stagingColumns, "source")).append(')');
		}
		return sql.toString();
	}

	private void appendMatch(final StringBuilder sql, final List<Column> keys) {
		for (int i = 0; i < keys.size(); i++) {
			if (i > 0) {
				sql.append(" AND ");
			}
			final String name = quote(keys.get(i).getName());
			sql.append("target.").append(name).append(" = source.").append(name);
		}
	}

	@Override
	protected BulkOption stagingBulkOption(final BulkOption source) {
		final BulkOption option = source == null ? BulkOption.defaults() : source;
		return BulkOption.builder().batchSize(option.getBatchSize()).bulkCopyTimeout(option.getBulkCopyTimeout())
				.keepIdentity(true).keepNulls(true).build();
	}

	@Override
	protected String stagingName(final BulkUpsertOption options) {
		final String name = CommonUtils.isEmpty(options.getStagingTableName())
				? "SQLAPP_UP_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
				: options.getStagingTableName();
		if (!name.matches("[A-Za-z][A-Za-z0-9_$#]{0,29}")) {
			throw new IllegalArgumentException("Invalid Oracle stagingTableName: " + name);
		}
		return name;
	}

	private String columnList(final List<Column> columns, final String alias) {
		final StringBuilder builder = new StringBuilder();
		for (int i = 0; i < columns.size(); i++) {
			if (i > 0) {
				builder.append(", ");
			}
			if (alias != null) {
				builder.append(alias).append('.');
			}
			builder.append(quote(columns.get(i).getName()));
		}
		return builder.toString();
	}

	private String quote(final String name) {
		return dialect.quote(name);
	}
}
