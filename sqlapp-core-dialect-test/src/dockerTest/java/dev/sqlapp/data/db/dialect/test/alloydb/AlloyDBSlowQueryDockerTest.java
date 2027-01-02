/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.alloydb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.slowquery.ReportSlowQueriesCommand;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;

/** Slow query report of AlloyDB Omni from {@code pg_stat_statements}. */
class AlloyDBSlowQueryDockerTest {

	/** The default of the image, which does not contain pg_stat_statements. */
	private static final String DEFAULT_LIBRARIES = "g_stats,google_columnar_engine,google_job_scheduler,"
			+ "google_ml_integration,google_storage";

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "google/alloydbomni:15.17.0", "google/alloydbomni:16.8.0", "google/alloydbomni:17.9.0" })
	void reportsStatements(String image) throws Exception {
		try (PostgreSQLContainer container = container(image).withCommand("postgres", "-c",
				"shared_preload_libraries=" + DEFAULT_LIBRARIES + ",pg_stat_statements")) {
			container.start();
			PGSimpleDataSource admin = dataSource(container, container.getUsername(), container.getPassword());
			ReportSlowQueriesCommand missing = command(admin, "missing.json");
			assertTrue(assertThrows(CommandException.class, missing::run).getMessage().contains("CREATE EXTENSION"));

			try (Connection conn = admin.getConnection(); Statement sql = conn.createStatement()) {
				sql.execute("CREATE SCHEMA monitoring");
				sql.execute("CREATE EXTENSION pg_stat_statements SCHEMA monitoring");
				sql.execute("CREATE TABLE public.orders (id int PRIMARY KEY, email text)");
				sql.execute("CREATE ROLE limited_reader LOGIN PASSWORD 'reader_pass'");
				sql.execute("GRANT USAGE ON SCHEMA monitoring TO limited_reader");
			}
			selectOrders(admin, 5);

			ReportSlowQueriesCommand first = command(admin, "first.json");
			first.run();
			SlowQueryReport report = first.getReport();
			assertEquals("AlloyDB", report.databaseProduct());
			assertEquals(SlowQuerySource.PG_STAT_STATEMENTS, report.source());
			assertTrue(report.complete(), report.incompleteReasons().toString());
			SlowQueryStatement orders = report.statements().stream()
					.filter(s -> s.maskedText() != null && s.maskedText().startsWith("SELECT email FROM public.orders"))
					.findFirst().orElseThrow();
			assertEquals(5L, orders.executions());
			assertFalse(Files.readString(directory.resolve("first.json")).contains("SECRET_ALLOYDB"));

			ReportSlowQueriesCommand limited = command(dataSource(container, "limited_reader", "reader_pass"),
					"limited.json");
			limited.run();
			assertFalse(limited.getReport().complete());
			assertTrue(limited.getReport().hiddenStatements().count() > 0);

			selectOrders(admin, 3);
			ReportSlowQueriesCommand compared = command(admin, "compared.json");
			compared.setBaselineReportFile(directory.resolve("first.json").toFile());
			compared.run();
			assertTrue(compared.getComparison().sameDatabase());
			SlowQueryStatementComparison comparison = compared.getComparison().statements().stream()
					.filter(s -> s.maskedText() != null && s.maskedText().startsWith("SELECT email FROM public.orders"))
					.findFirst().orElseThrow();
			assertEquals(3L, comparison.currentExecutions());
		}
	}

	@Test
	void namesTheMissingLibraryOfTheDefaultConfiguration() throws Exception {
		try (PostgreSQLContainer container = container("google/alloydbomni:17.9.0")) {
			container.start();
			PGSimpleDataSource admin = dataSource(container, container.getUsername(), container.getPassword());
			try (Connection conn = admin.getConnection(); Statement sql = conn.createStatement()) {
				sql.execute("CREATE EXTENSION pg_stat_statements");
			}
			ReportSlowQueriesCommand command = command(admin, "not-preloaded.json");
			assertTrue(assertThrows(CommandException.class, command::run).getMessage()
					.contains("shared_preload_libraries"));
		}
	}

	private static void selectOrders(PGSimpleDataSource ds, int times) throws Exception {
		try (Connection conn = ds.getConnection(); Statement sql = conn.createStatement()) {
			for (int i = 0; i < times; i++) {
				sql.execute("SELECT email FROM public.orders WHERE email = 'SECRET_ALLOYDB'");
			}
		}
	}

	private ReportSlowQueriesCommand command(PGSimpleDataSource ds, String file) {
		ReportSlowQueriesCommand command = new ReportSlowQueriesCommand();
		command.setDataSource(ds);
		command.setReportFile(directory.resolve(file).toFile());
		return command;
	}

	private static PostgreSQLContainer container(String image) {
		return new PostgreSQLContainer(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))
				.withSharedMemorySize(256L * 1024 * 1024).withStartupTimeout(Duration.ofMinutes(3));
	}

	private static PGSimpleDataSource dataSource(PostgreSQLContainer container, String user, String password) {
		PGSimpleDataSource ds = new PGSimpleDataSource();
		ds.setUrl(container.getJdbcUrl());
		ds.setUser(user);
		ds.setPassword(password);
		return ds;
	}
}
