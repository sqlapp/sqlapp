/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.util;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateUserFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

/** MySQL account provisioning with runtime credentials and the live session SQL mode. */
public final class MySqlUsers {
	private MySqlUsers() {
	}

	/**
	 * Creates one account using the server default authentication plugin. Returned SQL
	 * contains the plaintext credential and must not be logged or stored as metadata.
	 * This executes account DDL (implicit commit); it does not change session settings.
	 */
	public static List<SqlOperation> create(final Connection connection, final User user) throws SQLException {
		return execute(connection, user, SqlType.CREATE);
	}

	/** Drops one explicitly host-qualified account; missing accounts fail. */
	public static List<SqlOperation> drop(final Connection connection, final User user) throws SQLException {
		return execute(connection, user, SqlType.DROP);
	}

	private static List<SqlOperation> execute(final Connection connection, final User user, final SqlType type)
			throws SQLException {
		final var dialect = DialectResolver.getInstance().getDialect(connection);
		if (!"MySQL".equalsIgnoreCase(dialect.getProductName())) {
			throw new IllegalArgumentException("MySqlUsers requires a MySQL connection");
		}
		final User resolved = user.clone();
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(
				"SELECT @@SESSION.sql_mode, @@SESSION.character_set_client, @@SESSION.character_set_connection")) {
			if (!rows.next()) throw new SQLException("MySQL session context is unavailable");
			resolved.getSpecifics().put(MySqlCreateUserFactory.SQL_MODE, rows.getString(1));
			if (!"utf8mb4".equalsIgnoreCase(rows.getString(2)) || !"utf8mb4".equalsIgnoreCase(rows.getString(3))) {
				throw new IllegalArgumentException("MySqlUsers requires a UTF-8 JDBC connection with character_set_client and character_set_connection set to utf8mb4");
			}
		}
		final var operations = dialect.createSqlFactoryRegistry().createSqlRequired(resolved, type);
		try (var statement = connection.createStatement()) {
			for (final var operation : operations) statement.execute(operation.getSqlText());
		}
		return operations;
	}
}
