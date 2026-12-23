/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.bulk;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

/**
 * JDBC batch INSERT. Completed batches can remain after a later failure; there
 * is no rollback guarantee. Uses the driver's native bindings for all columns.
 */
public class ClickHouseBulkInsertExecutor extends JdbcBatchBulkInsertExecutor {
	public ClickHouseBulkInsertExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	public boolean supportsCallerTransactionAtomicity() {
		return false;
	}

	@Override
	public long execute(Connection connection, Table table, BulkOption options) throws SQLException {
		validateOptions(options);
		if (!connection.getAutoCommit())
			throw new SQLException(
					"ClickHouse bulk INSERT requires auto-commit; transaction guarantees are unavailable");
		return super.execute(connection, table, options);
	}

	@Override
	protected void bindValue(PreparedStatement statement, int index, Column column, Object value) throws SQLException {
		new dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseJdbcTypeHandler().setObject(statement, index, value,
				column);
	}
}
