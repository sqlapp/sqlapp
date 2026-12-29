/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.schema;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import dev.sqlapp.data.db.command.ExportSchemaXmlCommand;
import dev.sqlapp.data.db.command.GenerateDiffSqlCommand;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Real command composition using two private in-memory HSQLDB databases. */
class ReplayMigrationsDiffIntegrationTest {
	@TempDir Path dir;

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void replayAndFilteredExportProduceNoSqlInEitherDirection(boolean multipleSchemas) throws Exception {
		final JDBCDataSource replayDb = database();
		final JDBCDataSource targetDb = database();
		try {
			final Path sql = Files.createDirectory(dir.resolve("sql"));
			Files.writeString(sql.resolve("1_create.sql"), "CREATE TABLE PUBLIC.CUSTOMER(ID INT NOT NULL, NAME VARCHAR(20), CONSTRAINT CUSTOMER_PK PRIMARY KEY(ID));");
			if (multipleSchemas) Files.writeString(sql.resolve("2_app.sql"),
					"CREATE SCHEMA APP AUTHORIZATION DBA; CREATE TABLE APP.EVENT(ID INT NOT NULL, CONSTRAINT EVENT_PK PRIMARY KEY(ID));");
			final MigrationCommand migration = new MigrationCommand();
			migration.setDataSource(targetDb);
			migration.setSqlDirectory(sql.toFile());
			migration.run();
			final ReplayMigrationsCommand replay = new ReplayMigrationsCommand();
			replay.setDataSource(replayDb);
			replay.setReplayEnabled(true);
			replay.setSqlDirectory(sql.toFile());
			replay.setOutputFile(dir.resolve("before.xml").toFile());
			if (multipleSchemas) replay.setTarget("catalog");
			else assertEquals("schema", replay.getTarget());
			replay.run();

			final ExportSchemaXmlCommand export = new ExportSchemaXmlCommand();
			export.setDataSource(targetDb);
			export.setTarget(multipleSchemas ? "catalog" : "schema");
			export.setIncludeSchemas(multipleSchemas ? new String[] {"PUBLIC", "APP"} : new String[] {"PUBLIC"});
			export.setExcludeObjects("changelog", "changelog_repeatable");
			export.setDumpRows(false);
			export.setOutputDirectory(dir.toFile());
			export.setOutputFileName("target.xml");
			// Same catalog-only filter documented for exportSchemaXml.converter.
			export.setConverter(object -> {
				if (object instanceof Catalog catalog) {
					List.of(catalog.getSettings(), catalog.getRoles(), catalog.getUsers(), catalog.getRoleMembers(),
							catalog.getObjectPrivileges(), catalog.getColumnPrivileges(), catalog.getRoutinePrivileges(),
							catalog.getSchemaPrivileges(), catalog.getUserPrivileges(), catalog.getRolePrivileges())
							.forEach(List::clear);
				}
			});
			export.run();
			DbCommonObject<?> before = SchemaUtils.readXml(replay.getOutputFile());
			DbCommonObject<?> after = SchemaUtils.readXml(dir.resolve("target.xml").toFile());
			if (multipleSchemas) {
				assertEquals(List.of("APP", "PUBLIC"), ((Catalog) before).getSchemas().stream().map(Schema::getName).toList());
				assertEquals(((Catalog) after).getSchemas().stream().map(Schema::getName).toList(),
						((Catalog) before).getSchemas().stream().map(Schema::getName).toList());
			}
			assertNoSql(before, after);
			assertNoSql(after, before);
			if (multipleSchemas) {
				final Catalog reordered = ((Catalog) after).clone();
				final var schemas = new java.util.ArrayList<>(reordered.getSchemas());
				java.util.Collections.reverse(schemas);
				reordered.getSchemas().clear();
				reordered.getSchemas().addAll(schemas);
				assertNoSql(before, reordered);
				assertNoSql(reordered, before);
			}
		} finally {
			shutdown(replayDb);
			shutdown(targetDb);
		}
	}

	private void assertNoSql(DbCommonObject<?> before, DbCommonObject<?> after) {
		final GenerateDiffSqlCommand diff = new GenerateDiffSqlCommand();
		diff.setOriginal(before);
		diff.setTarget(after);
		diff.run();
		assertTrue(diff.getSqlOperations().isEmpty(), () -> diff.getSqlOperations().toString());
	}

	private JDBCDataSource database() {
		final JDBCDataSource ds = new JDBCDataSource();
		ds.setUrl("jdbc:hsqldb:mem:diffreplay" + UUID.randomUUID().toString().replace("-", ""));
		ds.setUser("SA");
		ds.setPassword("");
		return ds;
	}

	private void shutdown(JDBCDataSource ds) throws Exception {
		try (var c = ds.getConnection(); var s = c.createStatement()) { s.execute("SHUTDOWN"); }
	}
}
