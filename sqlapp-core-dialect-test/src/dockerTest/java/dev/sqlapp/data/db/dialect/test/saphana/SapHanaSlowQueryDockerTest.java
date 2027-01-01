/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.saphana;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import com.sap.db.jdbcext.DataSourceSAP;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.slowquery.ReportSlowQueriesCommand;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;

/** Slow query report from the SQL plan cache of a disposable SAP HANA container. */
class SapHanaSlowQueryDockerTest {
	private static final String PASSWORD = "HxeTest9xA";
	private static final String BY_NOTE = "SELECT ID FROM APP.ORDERS WHERE NOTE = ?";
	private static final String STATISTICS = "ALTER SYSTEM ALTER CONFIGURATION ('indexserver.ini', 'DATABASE') "
			+ "SET ('sql', 'plan_cache_statistics_enabled') = '%s' WITH RECONFIGURE";

	@TempDir
	Path directory;

	@Test
	void reportsAndCompares() throws Exception {
		try (var container = new GenericContainer<>("saplabs/hanaexpress:2.00.088.00.20251110.1")
				.withCopyToContainer(Transferable.of("{\"master_password\":\"" + PASSWORD + "\"}"), "/hana/password.json")
				.withCommand("--passwords-url", "file:///hana/password.json", "--agree-to-sap-license",
						"--dont-check-system")
				.withExposedPorts(39041)
				.withCreateContainerCmdModifier(
						command -> command.withHostName("hxehost").getHostConfig().withShmSize(1L << 30))
				.waitingFor(Wait.forLogMessage(".*Startup finished.*", 1).withStartupTimeout(Duration.ofMinutes(15)))) {
			container.start();
			DataSource admin = source(container, "SYSTEM");
			DataSource app = source(container, "APP_USER");
			try (var connection = admin.getConnection(); var sql = connection.createStatement()) {
				System.out.println("HANA slow query verification: "
						+ connection.getMetaData().getDatabaseProductVersion());
				sql.execute("CREATE USER APP_USER PASSWORD \"" + PASSWORD + "\" NO FORCE_FIRST_PASSWORD_CHANGE");
				sql.execute("CREATE SCHEMA APP OWNED BY APP_USER");
				try (var user = app.getConnection(); var own = user.createStatement()) {
					own.execute("CREATE COLUMN TABLE APP.ORDERS (ID INTEGER PRIMARY KEY, NOTE NVARCHAR(50))");
					own.execute("CREATE PROCEDURE APP.COUNT_ORDERS() LANGUAGE SQLSCRIPT AS BEGIN DECLARE N INTEGER; "
							+ "SELECT COUNT(*) INTO N FROM APP.ORDERS WHERE NOTE = 'SECRET_STATIC'; END");
					byNote(user, 5, "A");
					byNote(user, 1, "B");
					own.execute("CALL APP.COUNT_ORDERS()");

					// 1. A user without CATALOG READ sees its own statements, and the report says so
					ReportSlowQueriesCommand limited = command(app, "limited");
					limited.run();
					assertFalse(limited.getReport().complete());
					assertTrue(limited.getReport().incompleteReasons().getFirst().contains("CATALOG READ"));
					sql.execute("GRANT CATALOG READ TO APP_USER");

					// 2. Statements with other literals are other entries
					ReportSlowQueriesCommand baseline = command(app, "baseline");
					baseline.run();
					SlowQueryReport report = baseline.getReport();
					assertEquals(SlowQuerySource.M_SQL_PLAN_CACHE, report.source());
					assertTrue(report.complete(), report.incompleteReasons().toString());
					assertTrue(report.databaseIdentity().isComplete());
					assertTrue(report.databaseVersion().startsWith("2."), report.databaseVersion());
					assertEquals(2, report.statements().stream().filter(s -> BY_NOTE.equals(s.maskedText())).count());
					SlowQueryStatement byNote = executed(report, 5);
					assertEquals("APP_USER", byNote.schema());
					assertTrue(byNote.totalTimeMs() > 0 && byNote.maxTimeMs() > 0 && byNote.totalCpuTimeMs() > 0);
					assertNull(byNote.totalLogicalReads());
					assertFalse(byNote.statsSince().isBefore(report.periodStart()));
					assertFalse(byNote.statsSince().isAfter(report.reportedAt()));
					assertTrue(Duration.between(report.reportedAt(), Instant.now()).abs().toMinutes() < 5);
					assertEquals(1L, statement(report, "SELECT COUNT(*)  FROM APP.ORDERS").executions(),
							"SQL of a procedure");
					assertNoSecret("baseline");

					// 3. DDL keeps the counters, so the baseline is still subtracted
					own.execute("ALTER TABLE APP.ORDERS ADD (EXTRA INTEGER)");
					byNote(user, 3, "A");
					SlowQueryStatementComparison grown = compare(app, byNote.identifier());
					assertEquals(3L, grown.currentExecutions());
					assertTrue(grown.estimate());

					// 4. A new entry starts again
					sql.execute("ALTER SYSTEM CLEAR SQL PLAN CACHE");
					byNote(user, 9, "A");
					SlowQueryStatementComparison again = compare(app, byNote.identifier());
					assertTrue(again.resetOccurred());
					assertEquals(9L, again.currentExecutions());
				}

				// 5. Limit and window
				ReportSlowQueriesCommand one = command(admin, "one");
				one.setMaxStatements(1);
				one.run();
				assertTrue(one.getReport().truncated());
				assertEquals(1, one.getReport().statements().size());
				ReportSlowQueriesCommand window = command(admin, "window");
				window.setWindow(Duration.ofHours(1));
				assertThrows(CommandException.class, window::run);

				// 6. Statistics that are switched off
				sql.execute(STATISTICS.formatted("false"));
				CommandException disabled = assertThrows(CommandException.class, command(admin, "disabled")::run);
				assertTrue(disabled.getMessage().contains(STATISTICS.formatted("true")), disabled.getMessage());
				assertFalse(Files.exists(directory.resolve("disabled.json")));
			}
		}
	}

	private static SlowQueryStatement executed(SlowQueryReport report, long executions) {
		return report.statements().stream()
				.filter(s -> BY_NOTE.equals(s.maskedText()) && s.executions() == executions).findFirst().orElseThrow();
	}

	private static void byNote(Connection connection, int times, String literal) throws SQLException {
		try (var statement = connection.createStatement()) {
			for (int i = 0; i < times; i++) {
				statement.executeQuery("SELECT ID FROM APP.ORDERS WHERE NOTE = 'SECRET_" + literal + "'").close();
			}
		}
	}

	private SlowQueryStatementComparison compare(DataSource source, String identifier) {
		ReportSlowQueriesCommand command = command(source, "compared");
		command.setBaselineReportFile(directory.resolve("baseline.json").toFile());
		command.run();
		assertTrue(command.getComparison().sameDatabase());
		return command.getComparison().statements().stream().filter(s -> identifier.equals(s.identifier())).findFirst()
				.orElseThrow();
	}

	private ReportSlowQueriesCommand command(DataSource source, String name) {
		ReportSlowQueriesCommand command = new ReportSlowQueriesCommand();
		command.setDataSource(source);
		command.setReportFile(directory.resolve(name + ".json").toFile());
		command.setHtmlReportFile(directory.resolve(name + ".html").toFile());
		return command;
	}

	private static SlowQueryStatement statement(SlowQueryReport report, String text) {
		return report.statements().stream().filter(s -> s.maskedText() != null && s.maskedText().startsWith(text))
				.findFirst().orElseThrow(() -> new AssertionError(text + " not in "
						+ report.statements().stream().map(SlowQueryStatement::maskedText).toList()));
	}

	private void assertNoSecret(String name) throws Exception {
		for (String extension : new String[] { ".json", ".html" }) {
			assertFalse(Files.readString(directory.resolve(name + extension)).contains("SECRET_"), name + extension);
		}
	}

	private static DataSource source(GenericContainer<?> container, String user) {
		var source = new DataSourceSAP();
		source.setUrl("jdbc:sap://" + container.getHost() + ":" + container.getMappedPort(39041)
				+ "/?databaseName=HXE");
		source.setUser(user);
		source.setPassword(PASSWORD);
		return source;
	}
}
