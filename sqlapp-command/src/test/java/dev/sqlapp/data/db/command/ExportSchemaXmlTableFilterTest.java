/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.util.UUID;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.TableCollection;

class ExportSchemaXmlTableFilterTest {
	@TempDir Path dir;
	JDBCDataSource ds;
	@BeforeEach void setup() throws Exception {
		ds = new JDBCDataSource();
		ds.setUrl("jdbc:hsqldb:mem:exportfilter" + UUID.randomUUID().toString().replace("-", ""));
		ds.setUser("SA"); ds.setPassword("");
		try (var c = ds.getConnection(); var s = c.createStatement()) {
			for (String sql : new String[] {"CREATE SCHEMA APP AUTHORIZATION DBA", "CREATE SCHEMA OTHER AUTHORIZATION DBA",
					"CREATE TABLE APP.CUSTOMER(ID INT)", "CREATE TABLE APP.ORDERS(ID INT)",
					"CREATE TABLE APP.TMP_WORK(ID INT)", "INSERT INTO APP.CUSTOMER VALUES(1)",
					"CREATE TABLE OTHER.CUSTOMER(OTHER_ID INT)", "CREATE VIEW APP.TMP_VIEW AS SELECT ID FROM APP.CUSTOMER",
					"CREATE SEQUENCE APP.TMP_SEQ"}) s.execute(sql);
		}
	}
	@AfterEach void shutdown() throws Exception {
		try (var c = ds.getConnection(); var s = c.createStatement()) { s.execute("SHUTDOWN"); }
	}
	ExportSchemaXmlCommand command(String target) {
		var command = new ExportSchemaXmlCommand();
		command.setDataSource(ds); command.setTarget(target); command.setDumpRows(false);
		command.setIncludeSchemas("APP", "OTHER");
		command.setOutputDirectory(dir.toFile()); command.setOutputFileName("schema.xml");
		return command;
	}
	@Test void catalogExcludesTablesAndRowsWithoutFilteringViewsOrSequences() throws Exception {
		var command = command("catalog");
		command.setExcludeTables("TMP_*");
		command.setDumpRows(true);
		command.run();
		var catalog = (Catalog) SchemaUtils.readXml(dir.resolve("schema.xml").toFile());
		var app = catalog.getSchemas().get("APP");
		assertEquals(2, app.getTables().size());
		assertNull(app.getTables().get("TMP_WORK"));
		assertEquals(1, app.getTables().get("CUSTOMER").getRows().size());
		assertEquals(1, app.getViews().size());
		assertEquals(1, app.getSequences().size());
		assertEquals(1, catalog.getSchemas().get("OTHER").getTables().size());
	}
	@Test void schemaIncludesAreCombinedWithExclusionsAndObjectFilters() throws Exception {
		var command = command("schema");
		command.setIncludeSchemas("APP");
		command.setIncludeTables("APP.*");
		command.setExcludeTables("APP.TMP_*");
		command.setExcludeObjects("ORDERS");
		command.run();
		var schema = (Schema) SchemaUtils.readXml(dir.resolve("schema.xml").toFile());
		assertEquals(1, schema.getTables().size());
		assertNotNull(schema.getTables().get("CUSTOMER"));
		assertEquals(1, schema.getViews().size());
	}
	@Test void tableRootHonorsQualifiedNames() throws Exception {
		var command = command("tables");
		command.setIncludeTables("APP.CUSTOMER", "APP.ORDERS");
		command.setExcludeTables("APP.ORDERS");
		command.run();
		var tables = (TableCollection) SchemaUtils.readXml(dir.resolve("schema.xml").toFile());
		assertEquals(1, tables.size());
		assertEquals("CUSTOMER", tables.getFirst().getName());
		assertNotNull(tables.getFirst().getColumns().get("ID"));
		assertNull(tables.getFirst().getColumns().get("OTHER_ID"));
	}
	@Test void emptyTableIncludeDoesNotRestrictSelection() throws Exception {
		var command = command("schema"); command.setIncludeSchemas("APP");
		command.setIncludeTables(new String[0]); command.run();
		assertEquals(3, ((Schema) SchemaUtils.readXml(dir.resolve("schema.xml").toFile())).getTables().size());
	}
}
