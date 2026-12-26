/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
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

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.slowquery.ReportSlowQueriesCommand;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;
import dev.sqlapp.data.db.slowquery.StatementComparisonStatus;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

/**
 * Docker integration tests for PostgreSQL slow query reporting using
 * {@code pg_stat_statements}.
 */
class PostgresSlowQueryDockerTest {

	@TempDir
	Path tempDir;

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:11.22-bullseye", "postgres:12",
			"postgres:13", "postgres:14", "postgres:16", "postgres:17", "postgres:18.4" })
	void reportsSlowQueriesInCustomSchemaAndHandlesMissingPrivilegeAndMissingExtension(String image) throws Exception {
		try (PostgreSQLContainer pg = new PostgreSQLContainer(image).withCommand("postgres", "-c",
				"shared_preload_libraries=pg_stat_statements", "-c", "pg_stat_statements.track=all")) {
			pg.start();

			PGSimpleDataSource adminDs = dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());

			// 1. Missing extension fails with actionable error and writes no file
			Path missingExtJson = tempDir.resolve("missing-ext.json");
			ReportSlowQueriesCommand missingExtCmd = new ReportSlowQueriesCommand();
			missingExtCmd.setDataSource(adminDs);
			missingExtCmd.setReportFile(missingExtJson.toFile());
			CommandException missingExtEx = assertThrows(CommandException.class, missingExtCmd::run);
			assertTrue(missingExtEx.getMessage().contains("pg_stat_statements"));
			assertFalse(Files.exists(missingExtJson));

			// 2. Install extension in a non-public schema and generate workload with secret literals
			try (Connection conn = adminDs.getConnection(); Statement st = conn.createStatement()) {
				st.execute("CREATE SCHEMA monitoring");
				st.execute("CREATE EXTENSION pg_stat_statements SCHEMA monitoring");
				st.execute("CREATE TABLE public.orders (id int PRIMARY KEY, email text, amount int)");
				st.execute("INSERT INTO public.orders VALUES (1, 'SECRET_PG_EMAIL_001', 998877)");
				for (int i = 0; i < 5; i++) {
					st.execute("SELECT email FROM public.orders WHERE email = 'SECRET_PG_EMAIL_001' AND amount = 998877");
				}
				st.execute("CREATE ROLE limited_reader LOGIN PASSWORD 'reader_pass'");
				st.execute("GRANT USAGE ON SCHEMA monitoring TO limited_reader");
				st.execute("GRANT SELECT ON monitoring.pg_stat_statements TO limited_reader");
				if (major(image) >= 14) {
					st.execute("GRANT SELECT ON monitoring.pg_stat_statements_info TO limited_reader");
				}
			}

			// 3. Full report as admin
			Path jsonFile = tempDir.resolve("pg-" + image.replace(':', '_') + ".json");
			Path htmlFile = tempDir.resolve("pg-" + image.replace(':', '_') + ".html");
			ReportSlowQueriesCommand cmd = new ReportSlowQueriesCommand();
			cmd.setDataSource(adminDs);
			cmd.setReportFile(jsonFile.toFile());
			cmd.setHtmlReportFile(htmlFile.toFile());
			cmd.run();

			SlowQueryReport report = cmd.getReport();
			assertNotNull(report);
			assertEquals(SlowQuerySource.PG_STAT_STATEMENTS, report.source());
			assertEquals(SlowQueryAggregation.CUMULATIVE, report.aggregation());
			assertEquals("monitoring", report.sourceDetails().get("extensionSchema"));
			assertTrue(report.complete());
			assertFalse(report.statements().isEmpty());
			assertTrue(report.statements().stream().anyMatch(s -> s.textStatus() == StatementTextStatus.SHOWN));

			String json = Files.readString(jsonFile, StandardCharsets.UTF_8);
			String html = Files.readString(htmlFile, StandardCharsets.UTF_8);
			assertFalse(json.contains("SECRET_PG_EMAIL_001"));
			assertFalse(json.contains("998877"));
			assertFalse(html.contains("SECRET_PG_EMAIL_001"));
			assertFalse(html.contains("998877"));
			assertFalse(json.contains(pg.getJdbcUrl()));

			// 4. Rejects window option on cumulative source
			ReportSlowQueriesCommand badWindow = new ReportSlowQueriesCommand();
			badWindow.setDataSource(adminDs);
			badWindow.setReportFile(tempDir.resolve("bad-window.json").toFile());
			badWindow.setWindow(Duration.ofHours(1));
			assertThrows(CommandException.class, badWindow::run);

			// 5. Login without pg_read_all_stats sees incomplete report with hiddenStatements
			PGSimpleDataSource limitedDs = dataSource(pg.getJdbcUrl(), "limited_reader", "reader_pass");
			Path limitedJson = tempDir.resolve("pg-limited-" + image.replace(':', '_') + ".json");
			ReportSlowQueriesCommand limitedCmd = new ReportSlowQueriesCommand();
			limitedCmd.setDataSource(limitedDs);
			limitedCmd.setReportFile(limitedJson.toFile());
			limitedCmd.run();

			SlowQueryReport limitedReport = limitedCmd.getReport();
			assertFalse(limitedReport.complete());
			assertNotNull(limitedReport.hiddenStatements());
			assertTrue(limitedReport.hiddenStatements().count() > 0);
			assertTrue(limitedReport.statements().stream().noneMatch(s -> s.identifier() == null));

			// 6. Baseline comparison against earlier JSON report (Phase 2)
			try (Connection conn = adminDs.getConnection(); Statement st = conn.createStatement()) {
				for (int i = 0; i < 5; i++) {
					st.execute("SELECT email FROM public.orders WHERE email = 'SECRET_PG_EMAIL_001' AND amount = 998877");
				}
			}
			Path comparedJson = tempDir.resolve("pg-compared-" + image.replace(':', '_') + ".json");
			Path comparedHtml = tempDir.resolve("pg-compared-" + image.replace(':', '_') + ".html");
			ReportSlowQueriesCommand compareCmd = new ReportSlowQueriesCommand();
			compareCmd.setDataSource(adminDs);
			compareCmd.setBaselineReportFile(jsonFile.toFile());
			compareCmd.setReportFile(comparedJson.toFile());
			compareCmd.setHtmlReportFile(comparedHtml.toFile());
			compareCmd.setRegressionMinExecutions(1);
			compareCmd.setRegressionMinTotalTime(Duration.ZERO);
			compareCmd.run();

			assertNotNull(compareCmd.getComparison());
			assertTrue(compareCmd.getComparison().sameDatabase());
			assertTrue(compareCmd.getComparison().sameMajorVersion());
			// The 5 executions of the baseline are subtracted; without a reset time this is an estimate
			SlowQueryStatementComparison orders = orders(compareCmd);
			assertEquals(5L, orders.baselineExecutions());
			assertEquals(5L, orders.currentExecutions());
			assertFalse(orders.resetOccurred());
			assertEquals(major(image) < 14, orders.estimate());
			String comparedJsonText = Files.readString(comparedJson, StandardCharsets.UTF_8);
			String comparedHtmlText = Files.readString(comparedHtml, StandardCharsets.UTF_8);
			assertTrue(comparedJsonText.contains("\"comparison\""));
			assertTrue(comparedHtmlText.contains("Comparison against Baseline"));
			assertFalse(comparedJsonText.contains("SECRET_PG_EMAIL_001"));
			assertFalse(comparedHtmlText.contains("SECRET_PG_EMAIL_001"));

			// 7. A role that cannot read the system identifier must not compare without subtraction
			try (Connection conn = adminDs.getConnection(); Statement st = conn.createStatement()) {
				st.execute("REVOKE EXECUTE ON FUNCTION pg_catalog.pg_control_system() FROM PUBLIC");
			}
			Path unknownJson = tempDir.resolve("pg-unknown-" + image.replace(':', '_') + ".json");
			ReportSlowQueriesCommand unknownCmd = new ReportSlowQueriesCommand();
			unknownCmd.setDataSource(limitedDs);
			unknownCmd.setBaselineReportFile(jsonFile.toFile());
			unknownCmd.setReportFile(unknownJson.toFile());
			CommandException unknownEx = assertThrows(CommandException.class, unknownCmd::run);
			assertTrue(unknownEx.getMessage().contains("pg_control_system()"), unknownEx.getMessage());
			assertFalse(Files.exists(unknownJson));

			// The grant named in the message is sufficient
			try (Connection conn = adminDs.getConnection(); Statement st = conn.createStatement()) {
				st.execute("GRANT EXECUTE ON FUNCTION pg_catalog.pg_control_system() TO limited_reader");
			}
			unknownCmd.run();
			assertTrue(unknownCmd.getComparison().sameDatabase());

			// 8. After a reset current values are used as they are, when the reset time is known
			try (Connection conn = adminDs.getConnection(); Statement st = conn.createStatement()) {
				st.execute("SELECT monitoring.pg_stat_statements_reset()");
				for (int i = 0; i < 3; i++) {
					st.execute("SELECT email FROM public.orders WHERE email = 'SECRET_PG_EMAIL_001' AND amount = 998877");
				}
			}
			ReportSlowQueriesCommand resetCmd = new ReportSlowQueriesCommand();
			resetCmd.setDataSource(adminDs);
			resetCmd.setBaselineReportFile(jsonFile.toFile());
			resetCmd.setReportFile(tempDir.resolve("pg-reset.json").toFile());
			resetCmd.run();
			SlowQueryStatementComparison afterReset = orders(resetCmd);
			if (major(image) >= 14) {
				assertTrue(afterReset.resetOccurred());
				assertEquals(3L, afterReset.currentExecutions());
			} else {
				assertEquals(StatementComparisonStatus.NOT_COMPARABLE, afterReset.status());
			}
		}
	}

	@Test
	void failsWhenPgStatStatementsIsNotPreloaded() throws Exception {
		try (PostgreSQLContainer pg = new PostgreSQLContainer("postgres:16")) {
			pg.start();
			PGSimpleDataSource ds = dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				st.execute("CREATE EXTENSION pg_stat_statements");
			}
			Path jsonFile = tempDir.resolve("not-preloaded.json");
			ReportSlowQueriesCommand cmd = new ReportSlowQueriesCommand();
			cmd.setDataSource(ds);
			cmd.setReportFile(jsonFile.toFile());
			CommandException ex = assertThrows(CommandException.class, cmd::run);
			assertTrue(ex.getMessage().contains("shared_preload_libraries"));
			assertFalse(Files.exists(jsonFile));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "postgres:13", "postgres:14", "postgres:17" })
	void reportsEvictedEntriesWhereTheServerCountsThem(String image) throws Exception {
		try (PostgreSQLContainer pg = new PostgreSQLContainer(image).withCommand("postgres", "-c",
				"shared_preload_libraries=pg_stat_statements", "-c", "pg_stat_statements.max=100")) {
			pg.start();
			PGSimpleDataSource ds = dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				st.execute("CREATE EXTENSION pg_stat_statements");
				for (int i = 0; i < 300; i++) {
					st.execute("SELECT 1 AS c" + i + ", " + "1,".repeat(i) + "1");
				}
			}
			ReportSlowQueriesCommand cmd = new ReportSlowQueriesCommand();
			cmd.setDataSource(ds);
			cmd.setReportFile(tempDir.resolve("evicted.json").toFile());
			cmd.run();
			boolean counted = major(image) >= 14;
			assertEquals(!counted, cmd.getReport().complete());
			assertEquals(counted,
					cmd.getReport().incompleteReasons().stream().anyMatch(r -> r.contains("evicted entries")));
		}
	}

	@Test
	void readsAnExtensionThatIsOlderThanTheServer() throws Exception {
		try (PostgreSQLContainer pg = new PostgreSQLContainer("postgres:14").withCommand("postgres", "-c",
				"shared_preload_libraries=pg_stat_statements")) {
			pg.start();
			PGSimpleDataSource ds = dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				st.execute("CREATE EXTENSION pg_stat_statements VERSION '1.7'");
				st.execute("SELECT count(*) FROM pg_catalog.pg_class");
			}
			ReportSlowQueriesCommand cmd = new ReportSlowQueriesCommand();
			cmd.setDataSource(ds);
			cmd.setReportFile(tempDir.resolve("old-extension.json").toFile());
			cmd.run();
			assertEquals("1.7", cmd.getReport().sourceDetails().get("extensionVersion"));
			assertNull(cmd.getReport().periodStart());
			assertTrue(cmd.getReport().statements().stream()
					.anyMatch(s -> s.maskedText() != null && s.maskedText().contains("pg_class")));
		}
	}

	private static int major(String image) {
		return Integer.parseInt(image.substring("postgres:".length()).split("[.-]")[0]);
	}

	private static SlowQueryStatementComparison orders(ReportSlowQueriesCommand cmd) {
		return cmd.getComparison().statements().stream()
				.filter(s -> s.maskedText() != null && s.maskedText().startsWith("SELECT email FROM public.orders"))
				.findFirst().orElseThrow();
	}

	private static PGSimpleDataSource dataSource(String jdbcUrl, String user, String password) {
		PGSimpleDataSource ds = new PGSimpleDataSource();
		ds.setUrl(jdbcUrl);
		ds.setUser(user);
		ds.setPassword(password);
		return ds;
	}
}
