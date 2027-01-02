/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;

class SqliteCatalogReaderTest {

	@Test
	void readsTheSettingsAndObjectsAndCreatesThemAgain() throws Exception {
		Catalog catalog;
		try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:");
				var statement = connection.createStatement()) {
			for (String sql : List.of("PRAGMA user_version = 7", "CREATE TABLE PARENT (ID INTEGER PRIMARY KEY, NAME TEXT)",
					"CREATE TABLE CHILD (ID INTEGER PRIMARY KEY, P_ID INTEGER REFERENCES PARENT (ID))",
					"CREATE INDEX IX ON CHILD (P_ID)", "CREATE VIEW A_V AS SELECT NAME FROM PARENT",
					"CREATE TRIGGER TR AFTER INSERT ON PARENT BEGIN INSERT INTO CHILD (P_ID) VALUES (NEW.ID); END")) {
				statement.execute(sql);
			}
			catalog = read(connection);
		}
		assertNull(catalog.getName());
		assertEquals("7", catalog.getSettings().get("user_version").getValue());
		try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:");
				var statement = connection.createStatement()) {
			var registry = DialectResolver.getInstance().getDialect(connection).createSqlFactoryRegistry();
			for (var operation : registry.createSql(catalog, SqlType.CREATE)) {
				statement.execute(operation.getSqlText());
			}
			statement.execute("INSERT INTO PARENT VALUES (1, 'a')");
			try (var rows = statement.executeQuery("SELECT P_ID, (SELECT NAME FROM A_V) FROM CHILD INDEXED BY IX WHERE P_ID = 1")) {
				assertTrue(rows.next());
				assertEquals("a", rows.getString(2));
			}
			assertEquals(1, read(connection).getSchemas().get("main").getTables().get("CHILD").getConstraints()
					.getForeignKeyConstraints().size());
		}
	}

	private static Catalog read(final Connection connection) {
		final List<Catalog> catalogs = DialectResolver.getInstance().getDialect(connection).getCatalogReader()
				.getAllFull(connection);
		assertEquals(1, catalogs.size());
		return catalogs.getFirst();
	}
}
