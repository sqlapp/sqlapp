/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import dev.sqlapp.data.db.command.ExportSchemaXmlCommand;
import dev.sqlapp.data.db.command.GenerateDiffSqlCommand;
import dev.sqlapp.data.db.command.migration.schema.MigrationCommand;
import dev.sqlapp.data.db.command.migration.schema.ReplayMigrationsCommand;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.diagnostics.DisposableSchemaScope;

/** Only connects to databases created inside this test's disposable containers. */
class MigrationReplayBaselineDockerTest {
	@TempDir Path dir;

	@ParameterizedTest @ValueSource(strings = {"schema", "catalog"})
	void postgresExportedBaselineWithDifferentDatabaseName(String root) throws Exception {
		try (var container = new PostgreSQLContainer("postgres:18.4").withDatabaseName("proddb")) {
			container.start();
			var production = source(container, container.getUsername(), container.getJdbcUrl());
			try (var c = production.getConnection(); var statement = c.createStatement()) {
				statement.execute("CREATE DATABASE replaydb");
				statement.execute("CREATE DATABASE fullreplaydb");
			}
			var replay = source(container, container.getUsername(), container.getJdbcUrl().replace("/proddb", "/replaydb"));
			var full = source(container, container.getUsername(), container.getJdbcUrl().replace("/proddb", "/fullreplaydb"));
			verify(production, replay, full, "public", root, true);
		}
	}

	@Test void mysql84ExportedBaseline() throws Exception {
		try (var container = new MySQLContainer("mysql:8.4").withDatabaseName("replaydb")) {
			container.start();
			var ds = source(container, "root", container.getJdbcUrl());
			verify(ds, ds, ds, "replaydb", "schema", false);
		}
	}

	@Test void mariadb114ExportedBaseline() throws Exception {
		try (var container = new MariaDBContainer("mariadb:11.4").withDatabaseName("replaydb").withUrlParam("sslMode", "disable")) {
			container.start();
			var ds = source(container, "root", container.getJdbcUrl());
			verify(ds, ds, ds, "replaydb", "schema", false);
		}
	}

	private void verify(DataSource production, DataSource replaySource, DataSource fullSource,
			String schema, String root, boolean differentCatalog) throws Exception {
		Path sql = Files.createDirectory(dir.resolve("sql"));
		Files.writeString(sql.resolve("1_initial.sql"), """
				CREATE TABLE replay_parent(id INTEGER NOT NULL, CONSTRAINT replay_parent_pk PRIMARY KEY(id));
				CREATE TABLE replay_child(id INTEGER NOT NULL, parent_id INTEGER,
				    CONSTRAINT replay_child_pk PRIMARY KEY(id),
				    CONSTRAINT replay_child_parent_fk FOREIGN KEY(parent_id) REFERENCES replay_parent(id));
				CREATE INDEX replay_child_parent_idx ON replay_child(parent_id);
				CREATE VIEW replay_initial_view AS SELECT id,parent_id FROM replay_child;
				INSERT INTO replay_parent VALUES(1);
				INSERT INTO replay_child VALUES(1,1);
				""");
		Files.writeString(sql.resolve("10_next.sql"), "ALTER TABLE replay_child ADD label VARCHAR(40);");
		Files.writeString(sql.resolve("R__view.sql"), "CREATE VIEW replay_final_view AS SELECT id,parent_id,label FROM replay_child;");
		var migration = new MigrationCommand(); migration.setDataSource(production); migration.setCloseDataSource(false);
		migration.setSqlDirectory(sql.toFile()); migration.setLastChangeToApply(1L); migration.run();
		var export = new ExportSchemaXmlCommand(); export.setDataSource(production); export.setCloseDataSource(false);
		export.setTarget(root); export.setIncludeSchemas(schema); export.setDumpRows(false);
		export.setOutputDirectory(dir.toFile()); export.setOutputFileName("baseline.xml"); export.run();
		// Keep the exported catalog identity and real history tables: no XML rewriting.
		var baseline = SchemaUtils.readXml(dir.resolve("baseline.xml").toFile());
		var baselineSchema = baseline instanceof Catalog catalog ? catalog.getSchemas().get(schema) : (Schema) baseline;
		assertNotNull(baselineSchema.getTables().get("changelog"));
		assertEquals(1, baselineSchema.getTables().get("replay_child").getConstraints().getForeignKeyConstraints().size());
		if (differentCatalog) assertEquals("proddb", baselineSchema.getCatalogName());
		else clean(production, schema);

		var full = configure(fullSource, sql, "full.xml"); full.run();
		var replay = configure(replaySource, sql, "replayed.xml");
		replay.setBaselineSchemaFile(dir.resolve("baseline.xml").toFile()); replay.setBaselineVersion(1L); replay.run();
		assertEquals(List.of(1L), replay.getBaselineAppliedVersions());
		assertEquals(List.of(10L), replay.getResult().migration().committedVersions());
		assertNull(replay.getResult().cleanupFailure());
		if (differentCatalog) assertTrue(replay.getResult().warnings().stream()
				.anyMatch(w -> w.contains("proddb") && w.contains("replaydb") && w.contains("will be created")));
		var expected = SchemaUtils.readXml(full.getOutputFile());
		var actual = (Schema) SchemaUtils.readXml(replay.getOutputFile());
		assertEquals(2, actual.getTables().size()); assertEquals(2, actual.getViews().size());
		if (differentCatalog) {
			try (var connection = replaySource.getConnection()) { assertEquals("replaydb", connection.getCatalog()); }
		}
		for (boolean reverse : new boolean[] {false, true}) {
			var diff = new GenerateDiffSqlCommand(); diff.setOriginal(reverse ? actual : expected);
			diff.setTarget(reverse ? expected : actual); diff.run();
			assertTrue(diff.getSqlOperations().isEmpty(), () -> diff.getSqlOperations().toString());
		}
		if (differentCatalog) {
			// Replaying in disposable DBs did not remove the exported source objects or rows.
			try (var c = production.getConnection(); var statement = c.createStatement(); var rows = statement.executeQuery("SELECT COUNT(*) FROM replay_child")) {
				assertTrue(rows.next()); assertEquals(1, rows.getInt(1));
			}
		}
	}

	private ReplayMigrationsCommand configure(DataSource ds, Path sql, String file) {
		var command = new ReplayMigrationsCommand(); command.setDataSource(ds); command.setCloseDataSource(false);
		command.setReplayEnabled(true); command.setSqlDirectory(sql.toFile()); command.setRepeatableMigrations(true);
		command.setOutputFile(dir.resolve(file).toFile()); return command;
	}

	private void clean(DataSource ds, String schema) throws Exception {
		try (var c = ds.getConnection()) {
			var dialect = DialectResolver.getInstance().getDialect(c);
			var scope = new DisposableSchemaScope(c, dialect, dialect.getCatalogReader().getCurrentCatalogName(c));
			String failure = scope.cleanUp(List.of(schema), List.of(), (statements, results) -> {
				try (var statement = c.createStatement()) {
					for (var operation : statements) statement.execute(operation.sql());
					return true;
				} catch (SQLException e) { throw new IllegalStateException(e); }
			});
			assertNull(failure);
		}
	}

	private DataSource source(JdbcDatabaseContainer<?> container, String username, String jdbcUrl) {
		return new DataSource() {
			public Connection getConnection() throws SQLException { return DriverManager.getConnection(jdbcUrl, username, container.getPassword()); }
			public Connection getConnection(String user, String password) throws SQLException { return DriverManager.getConnection(jdbcUrl, user, password); }
			public java.io.PrintWriter getLogWriter() { return null; }
			public void setLogWriter(java.io.PrintWriter writer) { }
			public void setLoginTimeout(int seconds) { }
			public int getLoginTimeout() { return 0; }
			public java.util.logging.Logger getParentLogger() { return java.util.logging.Logger.getGlobal(); }
			public <T> T unwrap(Class<T> type) throws SQLException { throw new SQLException("Not a wrapper"); }
			public boolean isWrapperFor(Class<?> type) { return false; }
		};
	}
}
