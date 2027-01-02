/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

/** Supplies the connection of one call and says who owns its transaction. */
interface ConnectionSource {

	Scope open() throws SQLException;

	/**
	 * A connection for one call.
	 *
	 * @param connection the connection
	 * @param owned      true when the engine commits or rolls back and closes it
	 */
	record Scope(Connection connection, boolean owned) implements AutoCloseable {
		@Override
		public void close() throws SQLException {
			if (owned) {
				connection.close();
			}
		}
	}

	static ConnectionSource owned(final DataSource dataSource) {
		return () -> new Scope(dataSource.getConnection(), true);
	}

	static ConnectionSource borrowed(final Connection connection) {
		return () -> new Scope(connection, false);
	}
}
