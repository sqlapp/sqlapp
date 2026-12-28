/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.schema;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;

class ReplayMigrationsBaselineTest {
	@TempDir Path dir;
	JDBCDataSource ds;
	Path sql;
	@BeforeEach void setup() throws Exception {
		ds = new JDBCDataSource();
		ds.setUrl("jdbc:hsqldb:mem:baseline" + UUID.randomUUID().toString().replace("-", ""));
		ds.setUser("SA"); ds.setPassword("");
		sql = Files.createDirectory(dir.resolve("sql"));
		baseline("PUBLIC").writeXml(dir.resolve("baseline.xml").toFile());
	}
	@AfterEach void shutdown() throws Exception { execute("SHUTDOWN"); }
	void execute(String text) throws Exception {
		try (var c = ds.getConnection(); var s = c.createStatement()) { s.execute(text); }
	}
	long count(String text) throws Exception {
		try (var c = ds.getConnection(); var s = c.createStatement(); var r = s.executeQuery(text)) { r.next(); return r.getLong(1); }
	}
	Schema baseline(String name) {
		var schema = new Schema(name);
		var table = new Table("ITEM");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		schema.getTables().add(table);
		return schema;
	}
	ReplayMigrationsCommand command() {
		var command = new ReplayMigrationsCommand();
		command.setReplayEnabled(true); command.setDataSource(ds);
		command.setSqlDirectory(sql.toFile()); command.setOutputFile(dir.resolve("before.xml").toFile());
		command.setBaselineSchemaFile(dir.resolve("baseline.xml").toFile()); command.setBaselineVersion(5L);
		return command;
	}
	Schema output() throws Exception { return (Schema) SchemaUtils.readXml(dir.resolve("before.xml").toFile()); }
	void assertClean() throws Exception { assertEquals(0, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC'")); }
	void failAndPreserve(ReplayMigrationsCommand command) throws Exception {
		Files.writeString(dir.resolve("before.xml"), "old XML");
		assertThrows(RuntimeException.class, command::run);
		assertEquals("old XML", Files.readString(dir.resolve("before.xml")));
	}

	@Test void marksCoveredFilesWithoutExecutingThemAndRunsHooksAndRepeatablesOnlyAfterBaseline() throws Exception {
		Files.writeString(sql.resolve("1_old.sql"), "INVALID COVERED SQL;");
		Files.writeString(sql.resolve("6_new.sql"), "ALTER TABLE ITEM ADD NAME VARCHAR(20); UPDATE ITEM SET NAME='six' WHERE ID=7;");
		Files.writeString(sql.resolve("R__view.sql"), "CREATE VIEW ITEM_VIEW AS SELECT ID,NAME FROM ITEM;");
		Path setup = Files.createDirectory(dir.resolve("setup")), finish = Files.createDirectory(dir.resolve("finish"));
		Files.writeString(setup.resolve("1_seed.sql"), "INSERT INTO ITEM VALUES(7);");
		Files.writeString(finish.resolve("1_verify.sql"), "CREATE TABLE FINALIZED AS (SELECT NAME FROM ITEM WHERE ID=7) WITH DATA;");
		var command = command(); command.setRepeatableMigrations(true); command.setKeepObjects(true);
		command.setSetupSqlDirectory(setup.toFile()); command.setFinalizeSqlDirectory(finish.toFile());
		command.run();
		assertEquals(List.of(1L), command.getBaselineAppliedVersions());
		assertEquals(List.of(6L), command.getResult().migration().committedVersions());
		assertEquals(1, count("SELECT COUNT(*) FROM FINALIZED WHERE NAME='six'"));
		assertEquals(1, output().getViews().size());
		assertTrue(output().getTables().get("ITEM").getRows().isEmpty());
		assertEquals(1, count("SELECT COUNT(*) FROM \"__sqlapp_replay_history_repeatable\""));
	}

	@Test void prunedHistoryNeedsNoFileOrHistoryRowAtTheBaselineBoundary() throws Exception {
		Files.writeString(sql.resolve("10_new.sql"), "ALTER TABLE ITEM ADD NAME VARCHAR(20);");
		var command = command(); command.run();
		assertEquals(List.of(), command.getBaselineAppliedVersions());
		assertEquals(List.of(10L), command.getResult().migration().committedVersions());
		assertEquals(2, output().getTables().get("ITEM").getColumns().size());
		assertClean();
	}

	@Test void baselineAboveHighestVersionWarnsAndStillRunsHooksWithNothingPending() throws Exception {
		Files.writeString(sql.resolve("1_old.sql"), "INVALID COVERED SQL;");
		Path setup = Files.createDirectory(dir.resolve("setup")), finish = Files.createDirectory(dir.resolve("finish"));
		Files.writeString(setup.resolve("1.sql"), "ALTER TABLE ITEM ADD SETUP_COL INT;");
		Files.writeString(finish.resolve("1.sql"), "ALTER TABLE ITEM ADD FINAL_COL INT;");
		var command = command(); command.setSetupSqlDirectory(setup.toFile()); command.setFinalizeSqlDirectory(finish.toFile());
		command.run();
		assertTrue(command.getResult().warnings().stream().anyMatch(w -> w.contains("exceeds")));
		assertEquals(3, output().getTables().get("ITEM").getColumns().size());
		assertClean();
	}

	@Test void emptyDirectoryWithBaselineIsValidWithoutEmptyHistoryWarning() throws Exception {
		var command = command(); command.run();
		assertTrue(command.getResult().warnings().isEmpty(), command.getResult().warnings().toString());
		assertEquals(1, output().getTables().size()); assertClean();
	}

	@Test void removesConfiguredHistoryIncludingRowsButRetainsSimilarlyNamedApplicationTables() throws Exception {
		var schema = baseline("PUBLIC");
		for (String name : List.of("CHANGELOG", "CHANGELOG_repeatable", "APP_CHANGELOG")) {
			var table = new Table(name); table.getColumns().add(new Column("ID").setDataType(DataType.INT));
			if (!name.startsWith("APP_")) table.getRows().add(row -> row.put("ID", 1));
			schema.getTables().add(table);
		}
		schema.writeXml(dir.resolve("baseline.xml").toFile());
		var command = command(); command.run();
		assertEquals(List.of("APP_CHANGELOG", "ITEM"), output().getTables().stream().map(Table::getName).sorted().toList());
		assertClean();
	}

	@Test void infersBaselineSchemasAndDropsOnlyNewSchemas() throws Exception {
		baseline("APP").writeXml(dir.resolve("baseline.xml").toFile());
		execute("CREATE SCHEMA OTHER AUTHORIZATION DBA; CREATE TABLE OTHER.KEEP_ME(ID INT)");
		Files.writeString(sql.resolve("10.sql"), "ALTER TABLE APP.ITEM ADD NAME VARCHAR(20);");
		var command = command(); command.run();
		assertEquals("APP", output().getName());
		assertEquals(0, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME='APP'"));
		assertEquals(1, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='OTHER'"));
		assertClean();
	}

	@Test void multischemaCatalogRequiresCatalogTargetBeforeMutation() throws Exception {
		var catalog = new Catalog(); catalog.getSchemas().add(baseline("PUBLIC")); catalog.getSchemas().add(baseline("APP"));
		catalog.writeXml(dir.resolve("baseline.xml").toFile());
		var command = command(); failAndPreserve(command); assertNull(command.getResult()); assertClean();
		command.setTarget("catalog"); command.run();
		assertEquals(2, ((Catalog) SchemaUtils.readXml(dir.resolve("before.xml").toFile())).getSchemas().size());
		assertEquals(0, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME='APP'"));
	}

	@Test void failureAfterBaselineCleansCreatedSchemaAndPreservesXml() throws Exception {
		baseline("APP").writeXml(dir.resolve("baseline.xml").toFile());
		Files.writeString(sql.resolve("10_fail.sql"), "INVALID SQL;");
		var command = command(); failAndPreserve(command);
		assertNull(command.getResult().cleanupFailure()); assertClean();
		assertEquals(0, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME='APP'"));
	}

	@Test void pairedSettingsMissingFileWrongRootRowsProductAndUncoveredScopeFailBeforeMutation() throws Exception {
		var command = command(); command.setBaselineVersion(null); failAndPreserve(command); assertClean();
		command = command(); command.setBaselineSchemaFile(null); failAndPreserve(command); assertClean();
		command = command(); command.setBaselineSchemaFile(dir.resolve("missing.xml").toFile()); failAndPreserve(command); assertClean();
		new Table("NOT_A_SCHEMA").writeXml(dir.resolve("baseline.xml").toFile());
		failAndPreserve(command()); assertClean();
		var schema = baseline("PUBLIC"); schema.getTables().get("ITEM").getRows().add(row -> row.put("ID", 1));
		schema.writeXml(dir.resolve("baseline.xml").toFile()); failAndPreserve(command()); assertClean();
		schema = baseline("PUBLIC"); schema.setProductName("PostgreSQL");
		schema.writeXml(dir.resolve("baseline.xml").toFile()); failAndPreserve(command()); assertClean();
		baseline("APP").writeXml(dir.resolve("baseline.xml").toFile());
		command = command(); command.setIncludeSchemas(List.of("PUBLIC")); failAndPreserve(command); assertClean();
	}

	@Test void nonEmptyBaselineSchemaIsNeverCleanedOnRefusal() throws Exception {
		baseline("APP").writeXml(dir.resolve("baseline.xml").toFile());
		execute("CREATE SCHEMA APP AUTHORIZATION DBA");
		execute("CREATE TABLE APP.KEEP_ME(ID INT)");
		execute("INSERT INTO APP.KEEP_ME VALUES(7)");
		var command = command(); failAndPreserve(command); assertNull(command.getResult());
		assertEquals(1, count("SELECT COUNT(*) FROM APP.KEEP_ME WHERE ID=7")); assertClean();
	}

	@Test void ambiguousHistoryRequiresQualificationAndServerObjectsAreNotProvisioned() throws Exception {
		var catalog = new Catalog();
		for (String name : List.of("APP", "PUBLIC")) {
			var schema = baseline(name);
			var history = new Table("CHANGELOG"); history.getColumns().add(new Column("ID").setDataType(DataType.INT));
			schema.getTables().add(history); catalog.getSchemas().add(schema);
		}
		catalog.getRoles().add(new dev.sqlapp.data.schemas.Role("DO_NOT_CREATE"));
		catalog.writeXml(dir.resolve("baseline.xml").toFile());
		var command = command(); command.setTarget("catalog"); failAndPreserve(command); assertNull(command.getResult()); assertClean();
		command.setBaselineHistoryTableName("APP.changelog"); command.run();
		var output = (Catalog) SchemaUtils.readXml(dir.resolve("before.xml").toFile());
		assertNull(output.getSchemas().get("APP").getTables().get("CHANGELOG"));
		assertNotNull(output.getSchemas().get("PUBLIC").getTables().get("CHANGELOG"));
		assertTrue(command.getResult().warnings().stream().anyMatch(w -> w.contains("server objects")));
		assertEquals(0, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.AUTHORIZATIONS WHERE AUTHORIZATION_NAME='DO_NOT_CREATE'"));
		assertClean();
	}

	@Test void baselineCreationFailureAlsoCleansPartiallyCreatedSchema() throws Exception {
		var schema = baseline("APP");
		schema.getViews().add(new dev.sqlapp.data.schemas.View("BAD_VIEW").setStatement("SELECT * FROM APP.DOES_NOT_EXIST"));
		schema.writeXml(dir.resolve("baseline.xml").toFile());
		var command = command(); failAndPreserve(command); assertNull(command.getResult().cleanupFailure());
		assertEquals(0, count("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME='APP'")); assertClean();
	}

	@Test void differingCatalogIdentityWarnsAndCreatesObjectsInReplayCatalog() throws Exception {
		var catalog = new Catalog("WRONG_DATABASE"); catalog.getSchemas().add(baseline("PUBLIC"));
		catalog.writeXml(dir.resolve("baseline.xml").toFile());
		var command = command(); command.setKeepObjects(true); command.setTarget("catalog"); command.run();
		String current;
		try (var connection = ds.getConnection()) {
			current = dev.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect(connection)
					.getCatalogReader().getCurrentCatalogName(connection);
		}
		assertTrue(command.getResult().warnings().stream().anyMatch(w -> w.contains("WRONG_DATABASE") && w.contains(current)));
		assertEquals(0, count("SELECT COUNT(*) FROM PUBLIC.ITEM"));
		assertEquals(current, ((Catalog) SchemaUtils.readXml(dir.resolve("before.xml").toFile())).getName());
	}
}
