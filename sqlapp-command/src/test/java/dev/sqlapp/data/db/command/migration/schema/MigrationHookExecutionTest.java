/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import org.hsqldb.jdbc.JDBCDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.migration.schema.DbVersionFileHandler.SqlFile;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;

/** Setup and finalize SQL run only when a version or repeatable is pending. */
class MigrationHookExecutionTest {
	@TempDir
	Path directory;
	private Path sql;
	private Path setup;
	private Path finish;
	private final JDBCDataSource dataSource = new JDBCDataSource();

	@BeforeEach
	void initialize() throws Exception {
		dataSource.setUrl("jdbc:hsqldb:mem:hooks_" + UUID.randomUUID());
		dataSource.setUser("SA");
		dataSource.setPassword("");
		try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE hook_log(phase VARCHAR(10))");
		}
		sql = Files.createDirectory(directory.resolve("sql"));
		setup = Files.createDirectory(directory.resolve("setup"));
		finish = Files.createDirectory(directory.resolve("finish"));
		Files.writeString(setup.resolve("1.sql"), "INSERT INTO hook_log VALUES('setup');");
		Files.writeString(finish.resolve("1.sql"), "INSERT INTO hook_log VALUES('finalize');");
	}

	private <T extends MigrationCommand> T configure(final T command) {
		command.setDataSource(dataSource);
		command.setCloseDataSource(false);
		command.setSqlDirectory(sql.toFile());
		command.setSetupSqlDirectory(setup.toFile());
		command.setFinalizeSqlDirectory(finish.toFile());
		command.setRepeatableMigrations(true);
		return command;
	}

	private void assertHookRuns(final int expected) throws Exception {
		try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
			for (final String phase : List.of("setup", "finalize")) {
				try (var rows = statement
						.executeQuery("SELECT COUNT(*) FROM hook_log WHERE phase='" + phase + "'")) {
					assertTrue(rows.next());
					assertEquals(expected, rows.getInt(1), phase);
				}
			}
		}
	}

	@Test
	void hooksRunOnlyWhenVersionOrRepeatableIsPending() throws Exception {
		configure(new MigrationCommand()).run();
		assertHookRuns(0);
		Files.writeString(sql.resolve("1_create.sql"), "CREATE TABLE sample(id INT);");
		configure(new MigrationCommand()).run();
		assertHookRuns(1);
		configure(new MigrationCommand()).run();
		assertHookRuns(1);
		Files.writeString(sql.resolve("R__data.sql"), "INSERT INTO sample VALUES(1);");
		configure(new MigrationCommand()).run();
		assertHookRuns(2);
		configure(new MigrationCommand()).run();
		assertHookRuns(2);
	}

	@Test
	void versionBeyondTheConfiguredLimitDoesNotRunHooks() throws Exception {
		Files.writeString(sql.resolve("10_later.sql"), "CREATE TABLE later(id INT);");
		final var command = configure(new MigrationCommand());
		command.setLastChangeToApply(5L);
		command.run();
		assertHookRuns(0);
	}

	@Test
	void planAndDryRunMatchSkippedHooks() throws Exception {
		Files.writeString(sql.resolve("1_create.sql"), "CREATE TABLE sample(id INT);");
		configure(new MigrationCommand()).run();
		final Path planFile = directory.resolve("plan.json");
		final Path dryRun = directory.resolve("plan.sql");
		final var planner = configure(new MigrationPlanCommand());
		planner.setOutputFile(planFile.toFile());
		planner.setDryRunOutputFile(dryRun.toFile());
		planner.run();
		assertEquals(0, planner.getPlan().setupStatements());
		assertEquals(0, planner.getPlan().finalizeStatements());
		assertFalse(Files.readString(dryRun).contains("hook_log"));
		final var approved = configure(new MigrationCommand());
		approved.setExpectedPlanFile(planFile.toFile());
		approved.run();
		assertHookRuns(1);
	}

	@Test
	void repeatableAppliedByAnotherRunBeforeTheLockDoesNotRunHooksAgain() throws Exception {
		Files.writeString(sql.resolve("1_create.sql"), "CREATE TABLE sample(id INT);");
		configure(new MigrationCommand()).run();
		Files.writeString(sql.resolve("R__data.sql"), "INSERT INTO sample VALUES(1);");
		final var competitor = configure(new MigrationCommand());
		final var command = configure(new MigrationCommand() {
			@Override
			protected void executeChangeVersion(final Connection connection, final Dialect dialect, final Table table,
					final List<Row> rows, final List<SqlFile> files, final DbVersionHandler handler)
					throws SQLException {
				connection.commit();
				competitor.run();
				super.executeChangeVersion(connection, dialect, table, rows, files, handler);
			}
		});
		command.run();
		assertEquals(List.of("data"), competitor.getExecutionReport().committedRepeatables());
		assertEquals(List.of(), command.getExecutionReport().committedRepeatables());
		assertHookRuns(2);
	}
}
