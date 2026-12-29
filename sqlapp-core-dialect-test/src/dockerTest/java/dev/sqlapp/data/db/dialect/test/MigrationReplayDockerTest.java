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
import dev.sqlapp.data.db.command.migration.schema.ReplayMigrationsCommand;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.diagnostics.DisposableSchemaScope;

/** Owns disposable containers; never accepts an external database URL. */
class MigrationReplayDockerTest {
	@TempDir Path dir;
	@Test void postgres18() throws Exception {
		try (var container = new PostgreSQLContainer("postgres:18.4")) {
			container.start(); verify(source(container, container.getUsername()), "public", false);
		}
	}
	@ParameterizedTest @ValueSource(ints = {0, 1})
	void mysql84(int lowerCaseTableNames) throws Exception {
		try (var container = new MySQLContainer("mysql:8.4").withDatabaseName("replaydb")
				.withCommand("--lower-case-table-names=" + lowerCaseTableNames)) {
			container.start(); verify(source(container, "root"), "replaydb", true);
		}
	}
	@Test void mariadb114() throws Exception {
		try (var container = new MariaDBContainer("mariadb:11.4").withDatabaseName("replaydb").withUrlParam("sslMode", "disable")) {
			container.start(); verify(source(container, "root"), "replaydb", false);
		}
	}

	private void verify(DataSource ds, String current, boolean mysql) throws Exception {
		try (var c = ds.getConnection()) {
			System.out.println("Migration replay: " + c.getMetaData().getDatabaseProductName() + " " + c.getMetaData().getDatabaseProductVersion());
			if (mysql) assertNull(c.getSchema(), "Exercise Connector/J's default catalog database term");
			assertEquals(current, DialectResolver.getInstance().getDialect(c).getCatalogReader().getSchemaReader().getCurrentSchemaName(c));
		}
		execute(ds, "CREATE SCHEMA replay_unrelated", "CREATE TABLE replay_unrelated.keep_me(id INTEGER)", "INSERT INTO replay_unrelated.keep_me VALUES(7)");
		Path sql = Files.createDirectory(dir.resolve("sql"));
		Files.writeString(sql.resolve("1_create.sql"), "CREATE TABLE replay_item(id INTEGER NOT NULL, CONSTRAINT replay_item_pk PRIMARY KEY(id)); INSERT INTO replay_item VALUES(1);");
		Files.writeString(sql.resolve("R__view.sql"), "CREATE VIEW replay_view AS SELECT id FROM replay_item;");
		var replay = configure(ds, sql);
		replay.run();
		assertEquals(List.of(current), replay.getResult().schemas());
		assertNull(replay.getResult().cleanupFailure());
		assertEmpty(ds, current);
		String xml = Files.readString(replay.getOutputFile().toPath());
		Files.writeString(sql.resolve("2_bad.sql"), "THIS IS NOT SQL;");
		assertThrows(RuntimeException.class, replay::run);
		assertEquals(xml, Files.readString(replay.getOutputFile().toPath()));
		assertNull(replay.getResult().cleanupFailure());
		assertEmpty(ds, current);
		Files.delete(sql.resolve("2_bad.sql"));
		replay.setKeepObjects(true); replay.run();
		var export = new ExportSchemaXmlCommand();
		export.setDataSource(ds); export.setTarget("schema"); export.setIncludeSchemas(current); export.setDumpRows(false);
		export.setExcludeTables(ReplayMigrationsCommand.HISTORY_TABLE, ReplayMigrationsCommand.HISTORY_TABLE + "_repeatable");
		export.setOutputDirectory(dir.toFile()); export.setOutputFileName("target.xml"); export.run();
		var before = (Schema) SchemaUtils.readXml(replay.getOutputFile());
		var after = (Schema) SchemaUtils.readXml(dir.resolve("target.xml").toFile());
		for (boolean reverse : new boolean[] {false, true}) {
			var diff = new GenerateDiffSqlCommand(); diff.setOriginal(reverse ? after : before); diff.setTarget(reverse ? before : after); diff.run();
			assertTrue(diff.getSqlOperations().isEmpty(), () -> diff.getSqlOperations().toString());
		}
		assertThrows(RuntimeException.class, replay::run);
		var cased = configure(ds, sql); cased.setIncludeSchemas(List.of(current.toUpperCase(java.util.Locale.ROOT)));
		var failure = assertThrows(RuntimeException.class, cased::run);
		assertTrue(failure.getMessage().contains("case mismatch"), failure.getMessage());
		try (var c = ds.getConnection(); var s = c.createStatement(); var r = s.executeQuery("SELECT id FROM replay_unrelated.keep_me")) {
			assertTrue(r.next()); assertEquals(7, r.getInt(1));
		}
	}

	@Test void postgresTemporaryNamespacesAreNotOutputOrCleanupSchemas() throws Exception {
		try (var container = new PostgreSQLContainer("postgres:18.4")) {
			container.start(); var ds = source(container, container.getUsername());
			try (var keeper = ds.getConnection(); var statement = keeper.createStatement()) {
				statement.execute("CREATE TEMP TABLE keeper_temp(id INTEGER); INSERT INTO keeper_temp VALUES(9)");
				var sql = Files.createDirectory(dir.resolve("sql"));
				Files.writeString(sql.resolve("1_temp.sql"), "CREATE TEMP TABLE replay_temp(id INTEGER); CREATE TABLE replay_item(id INTEGER);");
				var replay = configure(ds, sql); replay.run();
				assertEquals(List.of("public"), replay.getResult().schemas());
				assertNull(replay.getResult().cleanupFailure());
				assertEquals("public", ((Schema) SchemaUtils.readXml(replay.getOutputFile())).getName());
				try (var result = statement.executeQuery("SELECT id FROM keeper_temp")) { assertTrue(result.next()); assertEquals(9, result.getInt(1)); }
			}
		}
	}

	private ReplayMigrationsCommand configure(DataSource ds, Path sql) {
		var replay = new ReplayMigrationsCommand(); replay.setDataSource(ds); replay.setReplayEnabled(true);
		replay.setSqlDirectory(sql.toFile()); replay.setRepeatableMigrations(true); replay.setOutputFile(dir.resolve("before.xml").toFile()); return replay;
	}
	private void assertEmpty(DataSource ds, String schema) throws Exception {
		try (var c = ds.getConnection()) {
			var dialect = DialectResolver.getInstance().getDialect(c);
			var read = new DisposableSchemaScope(c, dialect, dialect.getCatalogReader().getCurrentCatalogName(c)).read(schema);
			assertTrue(read.getTables().isEmpty()); assertTrue(read.getViews().isEmpty());
		}
	}
	private void execute(DataSource ds, String... sql) throws Exception {
		try (var c = ds.getConnection(); var statement = c.createStatement()) { for (var text : sql) statement.execute(text); }
	}
	private DataSource source(JdbcDatabaseContainer<?> container, String user) {
		return new DataSource() {
			public Connection getConnection() throws SQLException { return DriverManager.getConnection(container.getJdbcUrl(), user, container.getPassword()); }
			public Connection getConnection(String user, String password) throws SQLException { return DriverManager.getConnection(container.getJdbcUrl(), user, password); }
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
