/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.edb.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.slowquery.ReportSlowQueriesCommand;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;

/** Slow query report of EPAS from {@code pg_stat_statements}. */
class EdbOracleSlowQueryDockerTest {

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { EpasContainer.EPAS14, EpasContainer.EPAS15, EpasContainer.EPAS16, EpasContainer.EPAS17 })
	void reportsStatements(String image) throws Exception {
		try (EpasContainer container = new EpasContainer(image,
				EpasContainer.DEFAULT_LIBRARIES + ",pg_stat_statements")) {
			container.start();
			PGSimpleDataSource admin = container.admin();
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
			assertEquals("EDB Postgres Advanced Server", report.databaseProduct());
			assertEquals(SlowQuerySource.PG_STAT_STATEMENTS, report.source());
			assertTrue(report.complete(), report.incompleteReasons().toString());
			SlowQueryStatement orders = report.statements().stream()
					.filter(s -> s.maskedText() != null && s.maskedText().startsWith("SELECT email FROM public.orders"))
					.findFirst().orElseThrow();
			assertEquals(5L, orders.executions());
			assertFalse(Files.readString(directory.resolve("first.json")).contains("SECRET_EPAS"));

			ReportSlowQueriesCommand limited = command(container.dataSource("limited_reader", "reader_pass"),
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
		try (EpasContainer container = new EpasContainer(EpasContainer.EPAS17)) {
			container.start();
			PGSimpleDataSource admin = container.admin();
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
				sql.execute("SELECT email FROM public.orders WHERE email = 'SECRET_EPAS'");
			}
		}
	}

	private ReportSlowQueriesCommand command(PGSimpleDataSource ds, String file) {
		ReportSlowQueriesCommand command = new ReportSlowQueriesCommand();
		command.setDataSource(ds);
		command.setReportFile(directory.resolve(file).toFile());
		return command;
	}
}
