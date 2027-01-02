/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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

/** Slow query report from {@code dbe_perf.statement} of a disposable openGauss container. */
class OpenGaussSlowQueryTest {
	private static final OpenGaussTestDatabase DATABASE = new OpenGaussTestDatabase();

	@TempDir
	Path directory;

	@BeforeAll
	static void start() throws Exception {
		DATABASE.start();
		DATABASE.setting("instr_unique_sql_count", "1000");
		// SYSADMIN alone cannot read the schema dbe_perf
		DATABASE.gsql("postgres", "ALTER USER " + OpenGaussTestDatabase.USER + " MONADMIN");
	}

	@AfterAll
	static void stop() {
		DATABASE.stop();
	}

	@ParameterizedTest
	@ValueSource(strings = { OpenGaussTestDatabase.PG_DATABASE, OpenGaussTestDatabase.A_DATABASE,
			OpenGaussTestDatabase.B_DATABASE, OpenGaussTestDatabase.C_DATABASE })
	void reportsAndCompares(String database) throws Exception {
		String table = "sq_" + database;
		String byNote = "SELECT id FROM " + table + " WHERE note = ?";
		DataSource source = source(database, OpenGaussTestDatabase.USER, OpenGaussTestDatabase.PASSWORD);
		try (var connection = source.getConnection(); var sql = connection.createStatement()) {
			if (OpenGaussTestDatabase.B_DATABASE.equals(database)) {
				try (var extension = sql.executeQuery("SELECT 1 FROM pg_extension WHERE extname = 'dolphin'")) {
					assumeTrue(extension.next(), "sqlapp supports B databases only with dolphin");
				}
			}
			sql.execute("CREATE TABLE " + table + " (id integer PRIMARY KEY, note varchar(50))");
			byNote(connection, table, 5);
			try (var prepared = connection.prepareStatement("SELECT note, id FROM " + table + " WHERE id = ?")) {
				for (int i = 0; i < 12; i++) {
					prepared.setInt(1, i);
					prepared.executeQuery().close();
				}
			}
			sql.execute("PREPARE p_" + table + " AS SELECT id FROM " + table + " WHERE note = 'SECRET_PREPARE'");

			ReportSlowQueriesCommand baseline = command(source, "baseline");
			baseline.run();
			SlowQueryReport report = baseline.getReport();
			assertEquals(SlowQuerySource.OPENGAUSS_UNIQUE_SQL, report.source());
			assertEquals("openGauss", report.databaseProduct());
			assertTrue(report.databaseIdentity().isComplete());
			assertEquals(8192, report.pageSizeBytes());
			assertTrue(report.totalMeasuredTimeMs() > 0);
			assertTrue(Duration.between(report.reportedAt(), Instant.now()).abs().toMinutes() < 5);
			SlowQueryStatement statement = statement(report, byNote);
			assertEquals(5L, statement.executions());
			assertTrue(statement.totalTimeMs() > 0 && statement.maxTimeMs() <= statement.totalTimeMs());
			assertTrue(statement.totalLogicalReads() > 0);
			assertEquals(12L, statement(report, "SELECT note, id FROM " + table).executions());
			statement(report, "PREPARE p_" + table);
			for (String extension : new String[] { ".json", ".html" }) {
				assertFalse(Files.readString(directory.resolve("baseline" + extension)).contains("SECRET_"));
			}

			// DDL keeps the counters
			sql.execute("ALTER TABLE " + table + " ADD extra integer");
			byNote(connection, table, 3);
			SlowQueryStatementComparison grown = compare(source, statement.identifier());
			assertEquals(3L, grown.currentExecutions());
			assertTrue(grown.estimate());
		}
	}

	@Test
	void privilegesLimitsAndSettings() throws Exception {
		DataSource admin = source(OpenGaussTestDatabase.PG_DATABASE, OpenGaussTestDatabase.USER,
				OpenGaussTestDatabase.PASSWORD);
		DataSource limited = source(OpenGaussTestDatabase.PG_DATABASE, "sq_limited", "Limited@2026x");
		try (var connection = admin.getConnection(); var sql = connection.createStatement()) {
			sql.execute("CREATE USER sq_limited SYSADMIN PASSWORD 'Limited@2026x'");
			CommandException denied = assertThrows(CommandException.class, command(limited, "denied")::run);
			assertTrue(denied.getMessage().contains("MONADMIN"), denied.getMessage());
			assertFalse(Files.exists(directory.resolve("denied.json")));
			sql.execute("ALTER USER sq_limited MONADMIN");
			ReportSlowQueriesCommand granted = command(limited, "granted");
			granted.setMaxStatements(1);
			granted.run();
			assertTrue(granted.getReport().truncated());
			assertEquals(1, granted.getReport().statements().size());

			ReportSlowQueriesCommand window = command(admin, "window");
			window.setWindow(Duration.ofHours(1));
			assertThrows(CommandException.class, window::run);
		}
		try {
			DATABASE.setting("instr_unique_sql_count", "5");
			ReportSlowQueriesCommand full = command(admin, "full");
			full.run();
			assertTrue(full.getReport().incompleteReasons().getFirst().contains("instr_unique_sql_count = 5"),
					full.getReport().incompleteReasons().toString());
			DATABASE.setting("instr_unique_sql_count", "0");
			assertDisabled(admin, "instr_unique_sql_count=");
			DATABASE.setting("instr_unique_sql_count", "1000");
			DATABASE.setting("enable_resource_track", "off");
			assertDisabled(admin, "enable_resource_track=on");
		} finally {
			DATABASE.setting("enable_resource_track", "on");
			DATABASE.setting("instr_unique_sql_count", "1000");
		}
	}

	private void assertDisabled(DataSource source, String remedy) {
		CommandException disabled = assertThrows(CommandException.class, command(source, "disabled")::run);
		assertTrue(disabled.getMessage().contains(remedy), disabled.getMessage());
		assertFalse(Files.exists(directory.resolve("disabled.json")));
	}

	private static void byNote(Connection connection, String table, int times) throws SQLException {
		try (var statement = connection.createStatement()) {
			for (int i = 0; i < times; i++) {
				statement.executeQuery("SELECT id FROM " + table + " WHERE note = 'SECRET_" + i + "'").close();
			}
		}
	}

	private SlowQueryStatementComparison compare(DataSource source, String identifier) {
		ReportSlowQueriesCommand command = command(source, "compared");
		command.setBaselineReportFile(directory.resolve("baseline.json").toFile());
		command.run();
		assertTrue(command.getComparison().sameDatabase());
		return command.getComparison().statements().stream().filter(s -> identifier.equals(s.identifier()))
				.findFirst().orElseThrow();
	}

	private ReportSlowQueriesCommand command(DataSource source, String name) {
		ReportSlowQueriesCommand command = new ReportSlowQueriesCommand();
		command.setDataSource(source);
		command.setReportFile(directory.resolve(name + ".json").toFile());
		command.setHtmlReportFile(directory.resolve(name + ".html").toFile());
		return command;
	}

	private static SlowQueryStatement statement(SlowQueryReport report, String text) {
		return report.statements().stream()
				.filter(s -> s.maskedText() != null && s.maskedText().replaceAll("\\s*=\\s*", " = ").startsWith(text))
				.findFirst().orElseThrow(() -> new AssertionError(text + " not in "
						+ report.statements().stream().map(SlowQueryStatement::maskedText).toList()));
	}

	private static DataSource source(String database, String user, String password) {
		var source = new PGSimpleDataSource();
		source.setUrl(DATABASE.url(database, ""));
		source.setUser(user);
		source.setPassword(password);
		return source;
	}
}
