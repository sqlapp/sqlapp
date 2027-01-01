/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.data.schemas.TableSpaceFile;

class SqlServerTableSpaceSqlTest {
	private static TableSpace space() { return new TableSpace("archive].名").setCatalogName("db].名"); }
	private static String sql(TableSpace space, int major, SqlType type) {
		return DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0)
				.createSqlFactoryRegistry().createSqlRequired(space, type).getFirst().getSqlText();
	}

	@ParameterizedTest
	@ValueSource(ints = {9, 10, 11, 12, 13, 14, 15, 16, 17})
	void createsAndDropsEmptyFilegroupsInExplicitDatabase(int major) {
		assertEquals("ALTER DATABASE [db]].名] ADD FILEGROUP [archive]].名]", sql(space(), major, SqlType.CREATE));
		assertEquals("ALTER DATABASE [db]].名] REMOVE FILEGROUP [archive]].名]", sql(space(), major, SqlType.DROP));
	}

	@Test
	void roundTripsEmptyMetadataAndFlagsThroughXml() throws Exception {
		final var space = space().setReadOnly(false);
		space.getSpecifics().put("type", "ROWS_FILEGROUP"); space.getSpecifics().put("has_files", "false");
		final var catalog = new Catalog(space.getCatalogName()); catalog.getTableSpaces().add(space);
		final Catalog restored = SchemaUtils.readXml(new StringReader(catalog.asXml()));
		assertEquals(sql(space, 17, SqlType.CREATE), sql(restored.getTableSpaces().getFirst(), 17, SqlType.CREATE));
		assertEquals(Boolean.FALSE, restored.getTableSpaces().getFirst().getReadOnly());
		space.setDefault(true).setReadOnly(true);
		final Catalog states = SchemaUtils.readXml(new StringReader(catalog.asXml()));
		assertTrue(states.getTableSpaces().getFirst().isDefault());
		assertEquals(Boolean.TRUE, states.getTableSpaces().getFirst().getReadOnly());
	}

	@Test
	void refusesFilesUnknownPresenceAndUnsupportedStatesWithoutDroppingOptions() {
		for (var operation : List.of(SqlType.CREATE, SqlType.DROP)) {
			var space = space(); space.getTableSpaceFiles().add(new TableSpaceFile().setName("data"));
			assertThrows(IllegalArgumentException.class, () -> sql(space, 17, operation));
			for (String type : List.of("FILESTREAM_DATA_FILEGROUP", "MEMORY_OPTIMIZED_DATA_FILEGROUP", "other")) {
				var special = space(); special.getSpecifics().put("type", type);
				assertThrows(IllegalArgumentException.class, () -> sql(special, 17, operation));
			}
			var unknown = space(); unknown.getSpecifics().put("type", "ROWS_FILEGROUP");
			assertThrows(IllegalArgumentException.class, () -> sql(unknown, 17, operation));
			for (String hasFiles : List.of("true", "unknown")) {
				var files = space(); files.getSpecifics().put("has_files", hasFiles);
				assertThrows(IllegalArgumentException.class, () -> sql(files, 17, operation));
			}
			assertThrows(IllegalArgumentException.class, () -> sql(space().setDefault(true), 17, operation));
			assertThrows(IllegalArgumentException.class, () -> sql(space().setReadOnly(true), 17, operation));
			assertThrows(IllegalArgumentException.class, () -> sql(space().setName("PRIMARY"), 17, operation));
			assertThrows(IllegalArgumentException.class, () -> sql(space().setLocation("path"), 17, operation));
		}
	}

	@Test
	void requiresNamesAndLeaves2000OnExistingPath() {
		assertThrows(IllegalArgumentException.class, () -> sql(new TableSpace("archive"), 17, SqlType.CREATE));
		for (String name : new String[] {null, "", " ", "a\0b", "x".repeat(129)})
			assertThrows(IllegalArgumentException.class, () -> sql(space().setName(name), 17, SqlType.CREATE));
		var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", 8, 0, 0).createSqlFactoryRegistry();
		assertFalse(registry.getSqlFactory(space(), SqlType.CREATE) instanceof SqlServer2005CreateTableSpaceFactory);
	}
}
