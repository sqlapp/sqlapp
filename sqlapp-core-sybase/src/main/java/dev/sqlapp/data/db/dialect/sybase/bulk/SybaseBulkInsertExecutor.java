/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.bulk;

import java.sql.Connection;
import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

/** Sybase ASE streaming batch insert with identity-insert handling. */
public class SybaseBulkInsertExecutor extends JdbcBatchBulkInsertExecutor {
	private final Dialect dialect;

	public SybaseBulkInsertExecutor(final Dialect dialect) {
		super(dialect);
		this.dialect = dialect;
	}

	@Override
	public long execute(final Connection connection, final Table table, final BulkOption options) throws SQLException {
		final boolean keepIdentity = options != null && options.isKeepIdentity();
		final String name = dialect.createSqlBuilder().name(table, true).toString();
		if (!keepIdentity || !hasIdentity(connection, name)) {
			return super.execute(connection, table, options);
		}
		try (var statement = connection.createStatement()) {
			statement.execute("set identity_insert " + name + " on");
		}
		try {
			return super.execute(connection, table, options);
		} finally {
			try (var statement = connection.createStatement()) {
				statement.execute("set identity_insert " + name + " off");
			}
		}
	}

	/** The server rejects {@code set identity_insert} for a table without an IDENTITY column. */
	private static boolean hasIdentity(final Connection connection, final String name) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("select * from " + name + " where 1 = 0")) {
			final var columns = rows.getMetaData();
			for (int i = 1; i <= columns.getColumnCount(); i++) {
				if (columns.isAutoIncrement(i)) {
					return true;
				}
			}
			return false;
		}
	}
}
