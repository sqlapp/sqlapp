/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;

class HsqlUserAndDefragTest {

	@Test
	void recreatesUsersOfACatalogThatHaveAPassword() throws Exception {
		Catalog catalog;
		try (var connection = DriverManager.getConnection("jdbc:hsqldb:mem:user-source", "SA", "");
				var statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA S1");
			statement.execute("CREATE ROLE READER");
			statement.execute("CREATE USER \"u \"\"1\" PASSWORD 'old' ADMIN");
			statement.execute("CREATE USER PLAIN PASSWORD 'old'");
			statement.execute("ALTER USER \"u \"\"1\" SET INITIAL SCHEMA S1");
			catalog = DialectResolver.getInstance().getDialect(connection).getCatalogReader().getAllFull(connection)
					.getFirst();
			catalog.getSchemas().removeIf(schema -> !"S1".equals(schema.getName()));
			// Rights that the engine gives to PUBLIC are not part of this test.
			catalog.getObjectPrivileges().clear();
			catalog.getColumnPrivileges().clear();
			catalog.getRoutinePrivileges().clear();
		}
		try (var connection = DriverManager.getConnection("jdbc:hsqldb:mem:user-target", "SA", "");
				var statement = connection.createStatement()) {
			var dialect = DialectResolver.getInstance().getDialect(connection);
			var registry = dialect.createSqlFactoryRegistry();
			var user = catalog.getUsers().get("u \"1");
			assertThrows(IllegalArgumentException.class, () -> registry.createSql(user, SqlType.CREATE));
			user.setPassword("it's");
			for (var operation : registry.createSql(catalog, SqlType.CREATE)) {
				statement.execute(operation.getSqlText());
			}
			try (var other = DriverManager.getConnection("jdbc:hsqldb:mem:user-target", "u \"1", "it's");
					var rows = other.createStatement().executeQuery("VALUES (CURRENT_SCHEMA)")) {
				assertTrue(rows.next());
				assertEquals("S1", rows.getString(1));
			}
			var users = dialect.getCatalogReader().getUserReader().getAll(connection);
			assertTrue(users.stream().anyMatch(u -> u.getName().equals("u \"1") && u.isAdmin()));
			assertFalse(users.stream().anyMatch(u -> u.getName().equals("PLAIN")));
			for (var operation : registry.createSql(user, SqlType.DROP)) {
				statement.execute(operation.getSqlText());
			}
			assertEquals(1, dialect.getCatalogReader().getUserReader().getAll(connection).size());
		}
	}

	@Test
	void defragMakesTheDataFileSmaller(@TempDir Path directory) throws Exception {
		String url = "jdbc:hsqldb:file:" + directory.resolve("db").toString().replace('\\', '/');
		Path data = directory.resolve("db.data");
		try (var connection = DriverManager.getConnection(url, "SA", "");
				var statement = connection.createStatement()) {
			statement.execute("CREATE CACHED TABLE T(ID INT PRIMARY KEY, V VARCHAR(1000))");
			statement.execute("INSERT INTO T SELECT X, REPEAT('x', 900) FROM UNNEST(SEQUENCE_ARRAY(1, 20000, 1)) A(X)");
			statement.execute("CHECKPOINT");
			statement.execute("DELETE FROM T WHERE ID > 10");
			statement.execute("CHECKPOINT");
			long before = Files.size(data);
			var registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
			var operations = registry.createSqlRequired(SqlType.DEFRAG);
			assertEquals(SqlType.DEFRAG, operations.getFirst().getSqlType());
			statement.execute(operations.getFirst().getSqlText());
			assertTrue(Files.size(data) < before / 2, Files.size(data) + " of " + before);
			try (var rows = statement.executeQuery("SELECT COUNT(*) FROM T")) {
				assertTrue(rows.next());
				assertEquals(10, rows.getInt(1));
			}
			statement.execute("SHUTDOWN");
		}
	}
}
