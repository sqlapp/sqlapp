/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.bulk.MySqlBulkInsertExecutor;
import java.sql.Connection;
import java.sql.SQLException;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkInsertMethod;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutionScope;

/**
 * The MySQL LOAD DATA executor for TiDB. TiDB rejects a column named both in
 * the column list and in the SET clause, so the column carrying the abort guard
 * is read through a user variable.
 */
public class TiDbBulkInsertExecutor extends MySqlBulkInsertExecutor {
	private final JdbcBatchBulkInsertExecutor jdbc;
	/**
	 * Creates the executor.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDbBulkInsertExecutor(final Dialect dialect) {
		super(dialect);
		jdbc = new JdbcBatchBulkInsertExecutor(dialect);
	}

	@Override
	protected boolean readsGuardedColumnThroughVariable() {
		return true;
	}

	/** TiDB LOAD DATA does not enforce foreign keys; ordinary inserts must. */
	@Override
	public long execute(final Connection connection, final Table table, final BulkOption options) throws SQLException {
		if (!connection.getAutoCommit() || options != null && options.isUseTransaction()) {
			if (options != null && options.getInsertMethod() == BulkInsertMethod.NATIVE) {
				throw new SQLException("TiDB LOAD DATA cannot guarantee transaction preservation across supported releases; "
						+ "use insertMethod AUTO or JDBC_BATCH for transactional loading");
			}
			return executeBatch(connection, table, options);
		}
		String schema = table.getSchemaName();
		if (schema == null || schema.isEmpty()) {
			schema = table.getCatalogName();
		}
		if ("def".equals(schema)) {
			schema = null;
		}
		try (var statement = connection.prepareStatement(
				"SELECT 1 FROM information_schema.KEY_COLUMN_USAGE WHERE TABLE_SCHEMA = COALESCE(?, DATABASE())"
				+ " AND TABLE_NAME = ? AND REFERENCED_TABLE_NAME IS NOT NULL LIMIT 1")) {
			statement.setString(1, schema);
			statement.setString(2, table.getName());
			try (var rows = statement.executeQuery()) {
				if (rows.next()) {
					if (options != null && options.getInsertMethod() == BulkInsertMethod.NATIVE) {
						throw new SQLException("TiDB LOAD DATA does not enforce foreign key constraints on "
								+ table.getName() + "; use insertMethod AUTO or JDBC_BATCH");
					}
					return executeBatch(connection, table, options);
				}
			}
		}
		return super.execute(connection, table, options);
	}

	private long executeBatch(Connection connection, Table table, BulkOption options) throws SQLException {
		BulkOption effective = options == null ? BulkOption.defaults() : options;
		BulkOption batch = BulkOption.builder().batchSize(effective.getBatchSize())
				.bulkCopyTimeout(effective.getBulkCopyTimeout()).keepIdentity(effective.isKeepIdentity())
				.keepNulls(effective.isKeepNulls()).checkConstraints(effective.isCheckConstraints())
				.fireTriggers(effective.isFireTriggers()).tableLock(effective.isTableLock())
				.allowEncryptedValueModifications(effective.isAllowEncryptedValueModifications())
				.insertMethod(BulkInsertMethod.JDBC_BATCH).build();
		try (var scope = BulkUpsertExecutionScope.begin(connection, effective.isUseTransaction())) {
			try {
				long affected = jdbc.execute(connection, table, batch);
				scope.commit();
				return affected;
			} catch (SQLException | RuntimeException failure) {
				scope.rollback(failure);
				throw failure;
			}
		}
	}
}
