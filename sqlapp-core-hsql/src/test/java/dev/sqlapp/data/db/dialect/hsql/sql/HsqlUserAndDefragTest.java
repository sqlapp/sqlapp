/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.stream.Stream;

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
			statement.execute("CREATE TABLE S1.T (ID INTEGER, C CLOB)");
			statement.execute("CREATE SCHEMA \"s 2\" AUTHORIZATION READER");
			statement.execute("CREATE TABLE \"s 2\".T2 (ID INTEGER)");
			statement.execute("CREATE TABLE PUBLIC.P (ID INTEGER)");
			statement.execute("GRANT SELECT, DELETE ON S1.T TO READER");
			statement.execute("GRANT INSERT ON PUBLIC.P TO PUBLIC");
			statement.execute("CREATE ROLE WRITER");
			statement.execute("GRANT ALL ON S1.T TO WRITER WITH GRANT OPTION");
			statement.execute("CREATE USER \"u \"\"1\" PASSWORD 'old' ADMIN");
			statement.execute("CREATE USER PLAIN PASSWORD 'old'");
			statement.execute("ALTER USER \"u \"\"1\" SET INITIAL SCHEMA S1");
			catalog = DialectResolver.getInstance().getDialect(connection).getCatalogReader().getAllFull(connection)
					.getFirst();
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
			var copy = dialect.getCatalogReader().getAllFull(connection).getFirst();
			assertEquals(privileges(catalog), privileges(copy));
			assertTrue(privileges(copy).stream().anyMatch(text -> text.startsWith("READER DELETE S1.T")));
			assertTrue(privileges(copy).contains("WRITER TRIGGER S1.T"));
			catalog.getObjectPrivileges().removeIf(p -> "DELETE".equals(p.getPrivilege()));
			assertThrows(IllegalArgumentException.class, () -> registry.createSql(catalog, SqlType.CREATE));
			assertEquals("READER", catalog.getSchemas().get("s 2").getSpecifics().get("SCHEMA_OWNER"));
			assertEquals("READER", copy.getSchemas().get("s 2").getSpecifics().get("SCHEMA_OWNER"));
			assertNull(copy.getSchemas().get("S1").getSpecifics().get("SCHEMA_OWNER"));
			var users = dialect.getCatalogReader().getUserReader().getAll(connection);
			assertTrue(users.stream().anyMatch(u -> u.getName().equals("u \"1") && u.isAdmin()));
			assertFalse(users.stream().anyMatch(u -> u.getName().equals("PLAIN")));
			for (var operation : registry.createSql(user, SqlType.DROP)) {
				statement.execute(operation.getSqlText());
			}
			assertEquals(1, dialect.getCatalogReader().getUserReader().getAll(connection).size());
		}
	}

	private static List<String> privileges(Catalog catalog) {
		return Stream.concat(
				catalog.getObjectPrivileges().stream().map(
						p -> p.getGranteeName() + " " + p.getPrivilege() + " " + p.getSchemaName() + "." + p.getObjectName()),
				catalog.getColumnPrivileges().stream().map(p -> p.getGranteeName() + " " + p.getPrivilege() + " "
						+ p.getSchemaName() + "." + p.getObjectName() + "." + p.getColumnName()))
				.sorted().toList();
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
