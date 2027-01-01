package dev.sqlapp.data.db.dialect.mysql.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.DialectHolder;
import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.data.schemas.TableSpaceFile;

class MySqlTableSpaceSqlTest {
	private static TableSpace space() {
		final var space = new TableSpace("表`領域");
		space.getTableSpaceFiles().add(new TableSpaceFile("data'file.ibd", "data'file.ibd"));
		return space;
	}

	private static String sql(TableSpace space, int major, int minor, int patch, SqlType type) {
		return DialectResolver.getInstance().getDialect("MySQL", major, minor, patch)
				.createSqlFactoryRegistry().createSqlRequired(space, type).getFirst().getSqlText();
	}

	@ParameterizedTest
	@CsvSource({"5,7,6,MySql576,MySqlTableSpaceReader", "8,0,0,MySql800,MySqlTableSpaceReader",
		"8,0,3,MySql803,MySqlTableSpace803Reader", "8,0,12,MySql803,MySqlTableSpace803Reader",
		"8,0,13,MySql8013,MySqlTableSpace8013Reader", "8,0,16,MySql8016,MySqlTableSpace8013Reader",
		"8,0,22,MySql8019,MySqlTableSpace8013Reader", "8,0,23,MySql8023,MySqlTableSpace8023Reader",
		"8,1,0,MySql8023,MySqlTableSpace8023Reader", "8,4,0,MySql840,MySqlTableSpace8023Reader",
		"9,0,0,MySql900,MySqlTableSpace8023Reader"})
	void versionBoundaries(int major, int minor, int patch, String dialectName, String readerName) {
		final var dialect = DialectResolver.getInstance().getDialect("MySQL", major, minor, patch);
		assertEquals(dialectName, dialect.getClass().getSimpleName());
		assertEquals(readerName, dialect.getCatalogReader().getTableSpaceReader().getClass().getSimpleName());
		final var numeric = DialectHolder.getDialect(dialect, MySqlTinyInt1Mapping.NUMERIC);
		assertEquals(dialect.getClass(), numeric.getClass());
		assertEquals(dialect.getNextVersionDialect() == null ? null : dialect.getNextVersionDialect().getClass(),
				numeric.getNextVersionDialect() == null ? null : numeric.getNextVersionDialect().getClass());
		assertEquals("CREATE TABLESPACE `表``領域` ADD DATAFILE 'data''file.ibd' ENGINE=InnoDB", sql(space(), major, minor, patch, SqlType.CREATE));
		assertEquals("DROP TABLESPACE `表``領域`" + (major < 8 ? " ENGINE=InnoDB" : ""), sql(space(), major, minor, patch, SqlType.DROP));
	}

	@Test
	void oldVersionsRemainUnsupported() {
		for (int patch : List.of(0, 5)) {
			final var dialect = DialectResolver.getInstance().getDialect("MySQL", 5, 7, patch);
			assertNull(dialect.getCatalogReader().getTableSpaceReader());
			assertFalse(dialect.createSqlFactoryRegistry().getSqlFactory(space(), SqlType.CREATE) instanceof MySqlCreateTableSpaceFactory);
		}
	}

	@Test
	void retainsVersionedPhysicalOptions() {
		final var space = space();
		space.getSpecifics().put("PAGE_SIZE", "16384");
		space.getSpecifics().put("FILE_BLOCK_SIZE", "8192");
		space.getSpecifics().put("ENCRYPTION", "Y");
		space.getSpecifics().put("AUTOEXTEND_SIZE", "4194304");
		assertEquals("CREATE TABLESPACE `表``領域` ADD DATAFILE 'data''file.ibd' FILE_BLOCK_SIZE=8192 ENCRYPTION='Y' AUTOEXTEND_SIZE=4194304 ENGINE=InnoDB", sql(space, 8, 0, 23, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> sql(space, 8, 0, 22, SqlType.CREATE));
		space.getSpecifics().put("AUTOEXTEND_SIZE", "0");
		assertTrue(sql(space, 8, 0, 13, SqlType.CREATE).contains("ENCRYPTION='Y'"));
		assertThrows(IllegalArgumentException.class, () -> sql(space, 8, 0, 12, SqlType.CREATE));
		space.getSpecifics().put("ENCRYPTION", "N");
		assertFalse(sql(space, 5, 7, 6, SqlType.CREATE).contains("ENCRYPTION"));
	}

	@Test
	void replaysCompactSchemaXmlWithoutLosingTheExplicitPath() throws Exception {
		final var catalog = new dev.sqlapp.data.schemas.Catalog();
		catalog.getTableSpaces().add(space());
		final dev.sqlapp.data.schemas.Catalog restored = dev.sqlapp.data.schemas.SchemaUtils.readXml(
				new java.io.StringReader(catalog.asXml()));
		assertNull(restored.getTableSpaces().getFirst().getTableSpaceFiles().getFirst().getFilePath());
		assertEquals(sql(space(), 8, 4, 0, SqlType.CREATE), sql(restored.getTableSpaces().getFirst(), 8, 4, 0, SqlType.CREATE));
	}

	@Test
	void rejectsLossyOptionsAndUnsafeNames() {
		for (String name : new String[] {"", "bad\0name", "bad\uD800", "a/ts", "a\\ts", "x".repeat(65), "mysql", "innodb_system"}) {
			assertThrows(IllegalArgumentException.class, () -> sql(space().setName(name), 8, 4, 0, SqlType.CREATE), name);
		}
		assertThrows(IllegalArgumentException.class, () -> sql(new TableSpace("x"), 8, 4, 0, SqlType.CREATE));
		assertEquals("DROP TABLESPACE `x`", sql(new TableSpace("x"), 8, 4, 0, SqlType.DROP));
		for (var space : List.of(space().setReadOnly(true), space().setOwnerName("owner"), space().setLocation("dir"), space().setDefault(true))) {
			assertThrows(IllegalArgumentException.class, () -> sql(space, 8, 4, 0, SqlType.CREATE));
		}
		for (String key : List.of("ENGINE", "PAGE_SIZE", "FILE_BLOCK_SIZE", "ENCRYPTION", "AUTOEXTEND_SIZE", "UNKNOWN")) {
			final var space = space(); space.getSpecifics().put(key, "invalid");
			assertThrows(IllegalArgumentException.class, () -> sql(space, 8, 4, 0, SqlType.CREATE));
		}
		for (String path : new String[] {"", "bad\0file.ibd", "C:\\data.ibd", "data.txt"}) {
			final var space = space(); space.getTableSpaceFiles().getFirst().setFilePath(path);
			assertThrows(IllegalArgumentException.class, () -> sql(space, 8, 4, 0, SqlType.CREATE));
		}
		final var space = space(); space.getTableSpaceFiles().getFirst().setAutoExtensible(false);
		assertThrows(IllegalArgumentException.class, () -> sql(space, 8, 4, 0, SqlType.CREATE));
	}
}
