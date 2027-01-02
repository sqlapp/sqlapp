/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Catalog;

class DuckDbAttachedDatabaseTest {

	@Test
	void anAttachedFileIsACatalogWithItsPathAndAccessMode(@TempDir final Path directory) throws Exception {
		final String path = directory.resolve("other.db").toString();
		try (var connection = DriverManager.getConnection("jdbc:duckdb:"); var statement = connection.createStatement()) {
			statement.execute("ATTACH '" + path + "' AS other");
			statement.execute("DETACH other");
			statement.execute("ATTACH '" + path + "' AS other (READ_ONLY)");
			final var catalogs = DialectResolver.getInstance().getDialect(connection).getCatalogReader()
					.getAll(connection).stream().collect(Collectors.toMap(Catalog::getName, catalog -> catalog));
			final Catalog other = catalogs.get("other");
			assertTrue(other.getSpecifics().get("path").endsWith("other.db"));
			assertEquals("true", other.getSpecifics().get("readonly"));
			assertEquals("duckdb", other.getSpecifics().get("database_type"));
			statement.execute("USE memory");
			statement.execute("DETACH other");
		}
	}
}
