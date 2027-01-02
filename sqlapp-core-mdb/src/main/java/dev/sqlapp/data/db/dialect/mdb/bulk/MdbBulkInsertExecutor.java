/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mdb.bulk;

import java.sql.Connection;
import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

/**
 * Access insert with JDBC batches of UCanAccess. An AutoNumber column ignores a
 * supplied value and numbers the row itself, so AutoNumber is switched off while
 * identity values are kept. The switch is for the table, not for the connection.
 */
public class MdbBulkInsertExecutor extends JdbcBatchBulkInsertExecutor {
	private final Dialect dialect;

	public MdbBulkInsertExecutor(final Dialect dialect) {
		super(dialect);
		this.dialect = dialect;
	}

	@Override
	public long execute(final Connection connection, final Table table, final BulkOption options) throws SQLException {
		if (options == null || !options.isKeepIdentity() || table.getColumns().stream().noneMatch(Column::isIdentity)) {
			return super.execute(connection, table, options);
		}
		final String name = dialect.quote(table.getName());
		switchAutoNumber(connection, "DISABLE", name);
		Throwable failure = null;
		try {
			return super.execute(connection, table, options);
		} catch (SQLException | RuntimeException | Error e) {
			failure = e;
			throw e;
		} finally {
			try {
				switchAutoNumber(connection, "ENABLE", name);
			} catch (final SQLException e) {
				if (failure == null) {
					throw e;
				}
				failure.addSuppressed(e);
			}
		}
	}

	private static void switchAutoNumber(final Connection connection, final String action, final String table)
			throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(action + " AUTOINCREMENT ON " + table);
		}
	}
}
