/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.model;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Native PostgreSQL writer/read-write checks shared by managed
 * PostgreSQL-family engines.
 */
public final class PostgresModelConnections {
	private PostgresModelConnections() {
	}

	/**
	 * Requires the PostgreSQL JDBC driver (PgJDBC): the shared executor renders
	 * utility statements, such as CREATE VIEW with parameters, through its
	 * simple-query mode. A product with its own driver must be qualified first.
	 */
	public static void requirePgJdbc(Connection connection, String product) throws SQLException {
		if (!connection.isWrapperFor(org.postgresql.core.BaseConnection.class))
			throw new IllegalArgumentException(product
					+ " Transform requires the PostgreSQL JDBC driver (org.postgresql);"
					+ " connect with it, the driver " + connection.getMetaData().getDriverName() + " is not qualified");
	}

	/** Checks state without changing the caller's connection or transaction. */
	public static void requireWriter(Connection connection, String product) throws SQLException {
		if (connection.isReadOnly())
			throw new IllegalArgumentException(
					product + " Transform requires a writable JDBC connection to the writer endpoint");
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT pg_catalog.pg_is_in_recovery(), pg_catalog.current_setting('transaction_read_only')")) {
			if (!rows.next())
				throw new SQLException("Cannot determine " + product + " writer/read-only status");
			boolean recovery = rows.getBoolean(1);
			if (rows.wasNull())
				throw new SQLException("Cannot determine " + product + " writer status");
			String readOnly = rows.getString(2);
			if (!"on".equals(readOnly) && !"off".equals(readOnly))
				throw new SQLException("Cannot determine " + product + " transaction read-only status");
			if (recovery || "on".equals(readOnly))
				throw new IllegalArgumentException(product
						+ " Transform cannot execute on a reader or in a read-only transaction; use the writer endpoint and a read-write transaction");
		}
	}
}
