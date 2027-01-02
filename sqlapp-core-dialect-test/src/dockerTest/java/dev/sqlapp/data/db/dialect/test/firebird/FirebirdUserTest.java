/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.firebird;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdUsers;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

/** Users on disposable containers. */
class FirebirdUserTest {

	@ParameterizedTest
	@ValueSource(strings = { "v3.0", "v4.0", "v5.0" })
	void readsAndRecreatesUsers(String tag) throws Exception {
		try (var container = new GenericContainer<>("jacobalberty/firebird:" + tag).withEnv("ISC_PASSWORD", "masterkey")
				.withEnv("FIREBIRD_DATABASE", "test.fdb").withExposedPorts(3050).waitingFor(Wait.forListeningPort())) {
			container.start();
			String url = "jdbc:firebirdsql://" + container.getHost() + ":" + container.getMappedPort(3050)
					+ "//firebird/data/test.fdb?encoding=UTF8";
			try (var connection = DriverManager.getConnection(url, "SYSDBA", "masterkey")) {
				var created = new User("app \"1").setPassword("pass'1").setAdmin(true);
				created.setRemarks("it's a note");
				created.getSpecifics().put(FirebirdUsers.FIRST_NAME, "Ann");
				created.getSpecifics().put(FirebirdUsers.LAST_NAME, "O'Hara");
				execute(connection, created, SqlType.CREATE);
				execute(connection, new User("PLAIN").setPassword("plain"), SqlType.CREATE);

				var read = users(connection, "app \"1").getFirst();
				assertNull(read.getPassword());
				assertTrue(read.isAdmin());
				assertEquals("it's a note", read.getRemarks());
				assertEquals("Ann", read.getSpecifics().get(FirebirdUsers.FIRST_NAME));
				assertEquals("O'Hara", read.getSpecifics().get(FirebirdUsers.LAST_NAME));
				assertEquals("Srp", read.getSpecifics().get(FirebirdUsers.PLUGINS));
				assertFalse(users(connection, "PLAIN").getFirst().isAdmin());
				assertTrue(users(connection, null).size() >= 3);

				// An administrator sees all users, another user only itself
				try (var plain = DriverManager.getConnection(url, "PLAIN", "plain")) {
					assertEquals(List.of("PLAIN"), users(plain, null).stream().map(User::getName).toList());
				}

				// Recreated from the metadata, inactive this time
				execute(connection, read, SqlType.DROP);
				assertEquals(List.of(), users(connection, "app \"1"));
				read.setPassword("other");
				read.getSpecifics().put(FirebirdUsers.ACTIVE, "false");
				execute(connection, read, SqlType.CREATE);
				var again = users(connection, "app \"1").getFirst();
				assertEquals("false", again.getSpecifics().get(FirebirdUsers.ACTIVE));
				assertEquals(read.getRemarks(), again.getRemarks());
				assertThrows(SQLException.class, () -> DriverManager.getConnection(url, "\"app \"\"1\"", "other"));
			}
		}
	}

	private static List<User> users(Connection connection, String name) {
		var reader = DialectResolver.getInstance().getDialect(connection).getCatalogReader().getUserReader();
		reader.setObjectName(name);
		return reader.getAllFull(connection);
	}

	private static void execute(Connection connection, User user, SqlType type) throws SQLException {
		try (var statement = connection.createStatement()) {
			for (var operation : DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry()
					.createSqlRequired(user, type)) {
				statement.execute(operation.getSqlText());
			}
		}
	}
}
