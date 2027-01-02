/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;

import javax.sql.DataSource;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.ibm.db2.jcc.DB2SimpleDataSource;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.slowquery.ReportSlowQueriesCommand;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;

/** Slow query report from the package cache of disposable Db2 containers. */
class Db2SlowQueryDockerTest {
	private static final String BY_NOTE = "SELECT ID FROM ORDERS WHERE NOTE = ?";

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "icr.io/db2_community/db2:11.5.8.0", "icr.io/db2_community/db2:12.1.5.0" })
	void reportsAndCompares(String image) throws Exception {
		try (var container = new SqlReadyDb2Container(image)) {
			container.withEnv("TZ", "Asia/Tokyo");
			container.start();
			// The image accepts connections before it has configured the database
			for (int i = 0; i < 300 && !container.getLogs().contains("Setup has completed"); i++) {
				Thread.sleep(1000L);
			}
			DataSource admin = source(container, container.getUsername(), container.getPassword());
			try (var connection = admin.getConnection(); var sql = connection.createStatement()) {
				System.out.println("Db2 slow query verification: "
						+ connection.getMetaData().getDatabaseProductVersion());
				sql.execute("CREATE TABLE ORDERS (ID INTEGER NOT NULL PRIMARY KEY, NOTE VARCHAR(50))");
				sql.execute("CREATE PROCEDURE COUNT_ORDERS() LANGUAGE SQL BEGIN DECLARE I INTEGER DEFAULT 0; "
						+ "DECLARE N INTEGER; WHILE I < 300000 DO SET I = I + 1; END WHILE; "
						+ "SELECT COUNT(*) INTO N FROM ORDERS WHERE NOTE = 'SECRET_STATIC'; END");
				byNote(connection, 5);
				sql.execute("CALL COUNT_ORDERS()");

				// 1. Statements that differ in literals are one entry
				ReportSlowQueriesCommand baseline = command(admin, "baseline");
				baseline.run();
				SlowQueryReport report = baseline.getReport();
				assertEquals(SlowQuerySource.DB2_PACKAGE_CACHE, report.source());
				assertTrue(report.complete(), report.incompleteReasons().toString());
				assertTrue(report.databaseIdentity().isComplete());
				assertTrue(report.databaseVersion().startsWith(image.contains(":11") ? "11.5" : "12.1"),
						report.databaseVersion());
				SlowQueryStatement byNote = statement(report, BY_NOTE);
				assertEquals(5L, byNote.executions());
				assertTrue(byNote.totalLogicalReads() >= 0);
				assertTrue(Duration.between(report.reportedAt(), Instant.now()).abs().toMinutes() < 5,
						"UTC: " + report.reportedAt());
				assertFalse(byNote.statsSince().isBefore(report.periodStart()));
				assertFalse(byNote.statsSince().isAfter(report.reportedAt()));
				SlowQueryStatement call = statement(report, "CALL COUNT_ORDERS");
				assertTrue(call.totalTimeMs() > 0 && call.maxTimeMs() > 0 && call.totalCpuTimeMs() > 0);
				assertEquals(1L, statement(report, "SELECT COUNT(*) INTO").executions(), "static SQL of a routine");
				assertNoSecret("baseline");

				// 2. The baseline is subtracted
				for (int i = 0; i < 3; i++) {
					sql.execute("CALL COUNT_ORDERS()");
				}
				SlowQueryStatementComparison grown = compare(admin, call.identifier());
				assertEquals(3L, grown.currentExecutions());
				assertTrue(grown.estimate());

				// 3. DDL removes the entry, and the next execution starts a new one
				sql.execute("ALTER TABLE ORDERS ADD COLUMN EXTRA INTEGER");
				byNote(connection, 9);
				ReportSlowQueriesCommand again = command(admin, "again");
				again.run();
				SlowQueryStatement restarted = statement(again.getReport(), BY_NOTE);
				assertEquals(9L, restarted.executions());
				assertTrue(restarted.statsSince().isAfter(report.reportedAt()));

				// 4. Limit, text and window
				ReportSlowQueriesCommand limited = command(admin, "limited");
				limited.setMaxStatements(1);
				limited.run();
				assertTrue(limited.getReport().truncated());
				assertEquals(1, limited.getReport().statements().size());
				ReportSlowQueriesCommand window = command(admin, "window");
				window.setWindow(Duration.ofHours(1));
				assertThrows(CommandException.class, window::run);

				// 5. The error names the privileges, and they are sufficient
				container.execInContainer("bash", "-c", "useradd limited && echo limited:Limited9x | chpasswd");
				sql.execute("GRANT CONNECT ON DATABASE TO USER LIMITED");
				DataSource limitedUser = source(container, "limited", "Limited9x");
				CommandException denied = assertThrows(CommandException.class, command(limitedUser, "denied")::run);
				assertTrue(denied.getMessage().contains("GRANT EXECUTE ON FUNCTION"), denied.getMessage());
				assertFalse(Files.exists(directory.resolve("denied.json")));
				for (String function : new String[] { "MON_GET_PKG_CACHE_STMT", "MON_GET_DATABASE" }) {
					sql.execute("GRANT EXECUTE ON FUNCTION SYSPROC." + function + " TO USER LIMITED");
				}
				// A grant removes the dynamic statements from the package cache
				byNote(connection, 4);
				ReportSlowQueriesCommand granted = command(limitedUser, "granted");
				granted.run();
				assertEquals(4L, statement(granted.getReport(), BY_NOTE).executions());

				// 6. Executions without metrics
				sql.execute("CALL SYSPROC.ADMIN_CMD('UPDATE DB CFG USING MON_ACT_METRICS NONE')");
				try (var unmeasured = admin.getConnection()) {
					byNote(unmeasured, 2);
				}
				ReportSlowQueriesCommand partly = command(admin, "partly");
				partly.run();
				assertFalse(partly.getReport().complete());
				assertTrue(partly.getReport().incompleteReasons().getFirst().contains("MON_ACT_METRICS"));
				sql.execute("FLUSH PACKAGE CACHE DYNAMIC");
			}
		}
	}

	private static void byNote(Connection connection, int times) throws SQLException {
		try (var statement = connection.createStatement()) {
			for (int i = 0; i < times; i++) {
				statement.executeQuery("SELECT ID FROM ORDERS WHERE NOTE = 'SECRET_" + i + "'").close();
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

	private static DataSource source(SqlReadyDb2Container container, String user, String password) {
		var source = new DB2SimpleDataSource();
		source.setDriverType(4);
		source.setServerName(container.getHost());
		source.setPortNumber(container.getMappedPort(50000));
		source.setDatabaseName(container.getDatabaseName());
		source.setUser(user);
		source.setPassword(password);
		return source;
	}
}
