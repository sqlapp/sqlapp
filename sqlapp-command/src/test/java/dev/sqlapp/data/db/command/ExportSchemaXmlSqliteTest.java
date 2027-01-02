/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.zaxxer.hikari.HikariDataSource;

import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.SchemaUtils;

class ExportSchemaXmlSqliteTest {

	@Test
	void theDefaultTargetContainsTheTablesRowsAndSettings(@TempDir final Path directory) throws Exception {
		final var dataSource = new HikariDataSource();
		dataSource.setJdbcUrl("jdbc:sqlite:" + directory.resolve("a.db"));
		try (dataSource) {
			export(dataSource, directory);
		}
	}

	private static void export(final HikariDataSource dataSource, final Path directory) throws Exception {
		try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
			statement.execute("PRAGMA user_version = 7");
			statement.execute("CREATE TABLE T (ID INTEGER PRIMARY KEY)");
			statement.execute("INSERT INTO T VALUES (1)");
		}
		final var command = new ExportSchemaXmlCommand();
		command.setDataSource(dataSource);
		command.setOutputDirectory(directory.toFile());
		command.run();
		final var catalog = (Catalog) SchemaUtils.readXml(directory.resolve("Catalog.xml").toFile());
		assertEquals("7", catalog.getSettings().get("user_version").getValue());
		assertEquals(1, catalog.getSchemas().get("main").getTables().get("T").getRows().size());
	}
}
