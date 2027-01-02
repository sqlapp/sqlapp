/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Setting;

class SqliteSettingReaderTest {

	@Test
	void readsTheSettingsOfTheFileAndOfTheConnection(@TempDir Path directory) throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("s.db"));
				var statement = connection.createStatement()) {
			for (String sql : new String[] { "PRAGMA page_size = 8192", "PRAGMA journal_mode = WAL",
					"PRAGMA user_version = 7", "PRAGMA foreign_keys = ON", "CREATE TABLE T (ID INTEGER)" }) {
				statement.execute(sql);
			}
			var settings = DialectResolver.getInstance().getDialect(connection).getCatalogReader().getSettingReader()
					.getAllFull(connection).stream().collect(Collectors.toMap(Setting::getName, Setting::getValue));
			assertEquals("8192", settings.get("page_size"));
			assertEquals("wal", settings.get("journal_mode"));
			assertEquals("7", settings.get("user_version"));
			assertEquals("1", settings.get("foreign_keys"));
			assertEquals("UTF-8", settings.get("encoding"));
			assertNull(settings.get("page_count"), "a counter is not a setting");
		}
	}
}
