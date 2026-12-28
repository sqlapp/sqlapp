/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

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
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.slowquery.ReportSlowQueriesCommand;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;
import oracle.jdbc.pool.OracleDataSource;

/** Slow query report on real Oracle databases. */
class OracleSlowQueryDockerTest {

	private static final String PASSWORD = "testpass";

	private static final String BY_NOTE = "SELECT id FROM orders WHERE note = ?";

	private static final String BY_ID = "SELECT note FROM orders WHERE id = :?";

	/** Works for some hundredths of a second; Oracle leaves the time of a sleep out. */
	private static final String BUSY = "DECLARE t NUMBER := DBMS_UTILITY.GET_TIME; "
			+ "BEGIN WHILE DBMS_UTILITY.GET_TIME - t < ? LOOP NULL; END LOOP; END;";

	@TempDir
	Path tempDir;

	@ParameterizedTest
	@CsvSource({ "gvenzl/oracle-xe:18-slim-faststart, XEPDB1", "gvenzl/oracle-free:23-slim-faststart, FREEPDB1" })
	void reportsAndCompares(String image, String service) throws Exception {
		try (GenericContainer<?> container = new GenericContainer<>(image).withExposedPorts(1521)
				.withEnv("ORACLE_PASSWORD", PASSWORD).withEnv("APP_USER", "test").withEnv("APP_USER_PASSWORD", PASSWORD)
				.withEnv("TZ", "Asia/Tokyo").waitingFor(Wait.forLogMessage(".*DATABASE IS READY TO USE!.*", 1)
						.withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			OracleDataSource test = dataSource(container, service, "test");
			try (Connection sys = dataSource(container, service, "sys as sysdba").getConnection();
					Statement admin = sys.createStatement();
					Connection connection = test.getConnection();
					Statement statement = connection.createStatement()) {
				statement.execute("CREATE TABLE orders (id NUMBER PRIMARY KEY, note VARCHAR2(50))");
				admin.execute("ALTER SYSTEM FLUSH SHARED_POOL");
				Instant before = Instant.now().minusSeconds(120);
				byNote(connection, 5);
				byId(connection, 4);
				statement.execute(BUSY.replace("?", "30"));

				// 1. Errors name the privilege
				ReportSlowQueriesCommand denied = command(test, "denied");
				CommandException e = assertThrows(CommandException.class, denied::run);
				assertTrue(e.getMessage().contains("SELECT_CATALOG_ROLE"), e.getMessage());
				assertFalse(denied.getReportFile().exists());
				for (String view : new String[] { "SQL", "SQLSTATS", "DATABASE", "INSTANCE", "PARAMETER" }) {
					admin.execute("GRANT SELECT ON sys.v_$" + view + " TO test");
				}

				// 2. Statements that differ in literals are one entry
				ReportSlowQueriesCommand baseline = command(test, "baseline");
				baseline.setHtmlReportFile(tempDir.resolve("baseline.html").toFile());
				baseline.run();
				SlowQueryReport report = baseline.getReport();
				assertEquals(SlowQuerySource.V_SQL, report.source());
				assertEquals(SlowQueryAggregation.CUMULATIVE, report.aggregation());
				assertEquals(service, report.databaseIdentity().databaseName());
				assertEquals(8192, report.pageSizeBytes());
				assertTrue(report.complete(), report.incompleteReasons().toString());
				assertFalse(report.truncated());
				SlowQueryStatement byNote = statement(report, BY_NOTE);
				assertEquals(5L, byNote.executions());
				assertEquals(5, byNote.textCount());
				assertEquals(13, byNote.sqlId().length());
				assertEquals("TEST", byNote.schema());
				assertNotNull(byNote.totalCpuTimeMs());
				assertTrue(byNote.totalLogicalReads() > 0);
				assertTrue(byNote.statsSince().isAfter(before) && !byNote.statsSince().isAfter(report.reportedAt()),
						byNote.statsSince() + " in the time zone of the server");
				assertTrue(statement(report, BUSY).totalTimeMs() >= 250.0);
				assertTrue(report.statements().stream()
						.allMatch(s -> s.schema() == null || s.schema().equals("TEST")), "a known SYS is left out");
				String html = Files.readString(tempDir.resolve("baseline.html"), StandardCharsets.UTF_8);
				assertTrue(html.contains("sql_id=" + byNote.sqlId() + "; schema=TEST"));
				assertFalse(html.contains("SECRET_ORA"));
				assertFalse(Files.readString(tempDir.resolve("baseline.json"), StandardCharsets.UTF_8)
						.contains("SECRET_ORA"));

				// 3. The baseline is subtracted
				byId(connection, 3);
				SlowQueryStatementComparison grown = compare(test);
				assertEquals(3L, grown.currentExecutions());
				assertTrue(grown.estimate());

				// 4. DDL restarts the counter without a new FIRST_LOAD_TIME
				Thread.sleep(1100);
				statement.execute("ALTER TABLE orders ADD extra NUMBER");
				byId(connection, 9);
				SlowQueryStatementComparison again = compare(test);
				assertTrue(again.resetOccurred());
				assertEquals(9L, again.currentExecutions());

				// 5. A statement that only V$SQLSTATS still has. The databases here clear its values
				// when the cursor leaves, so a view hides the cursor instead.
				admin.execute("GRANT CREATE VIEW TO test");
				statement.execute("CREATE VIEW v$sql AS SELECT * FROM sys.v_$sql WHERE sql_text NOT LIKE '%WHERE id = :1%'");
				ReportSlowQueriesCommand gone = command(test, "gone");
				gone.setHtmlReportFile(tempDir.resolve("gone.html").toFile());
				gone.run();
				SlowQueryStatement byId = statement(gone.getReport(), BY_ID);
				assertEquals(9L, byId.executions());
				assertNull(byId.statsSince());
				assertTrue(byId.schema() == null || byId.schema().equals("TEST"), byId.schema());
				assertEquals("TEST", statement(gone.getReport(), BY_NOTE).schema());
				if (byId.schema() == null) {
					assertTrue(gone.getReport().sourceDetails().containsKey("statementsWithUnknownSchema"));
					assertTrue(Files.readString(tempDir.resolve("gone.html"), StandardCharsets.UTF_8)
							.contains("schema=unknown"));
				}
				statement.execute("DROP VIEW v$sql");

				// 6. Limit and options
				ReportSlowQueriesCommand limited = command(test, "limited");
				limited.setMaxStatements(1);
				limited.run();
				assertTrue(limited.getReport().truncated());
				assertEquals(1, limited.getReport().statements().size());
				assertNull(limited.getReport().totalMeasuredTimeMs());
				ReportSlowQueriesCommand window = command(test, "window");
				window.setWindow(Duration.ofHours(1));
				assertThrows(CommandException.class, window::run);
			}
		}
	}

	private static void byNote(Connection connection, int times) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			for (int i = 0; i < times; i++) {
				statement.executeQuery("SELECT id FROM orders WHERE note = 'SECRET_ORA_" + i + "'").close();
			}
		}
	}

	private static void byId(Connection connection, int times) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT note FROM orders WHERE id = ?")) {
			for (int i = 0; i < times; i++) {
				statement.setInt(1, i);
				statement.executeQuery().close();
			}
		}
	}

	private SlowQueryStatementComparison compare(OracleDataSource dataSource) {
		ReportSlowQueriesCommand command = command(dataSource, "compared");
		command.setBaselineReportFile(tempDir.resolve("baseline.json").toFile());
		command.run();
		assertTrue(command.getComparison().sameDatabase());
		return command.getComparison().statements().stream()
				.filter(s -> s.maskedText() != null && s.maskedText().strip().equals(BY_ID)).findFirst().orElseThrow();
	}

	private ReportSlowQueriesCommand command(OracleDataSource dataSource, String name) {
		ReportSlowQueriesCommand command = new ReportSlowQueriesCommand();
		command.setDataSource(dataSource);
		command.setReportFile(tempDir.resolve(name + ".json").toFile());
		return command;
	}

	private static SlowQueryStatement statement(SlowQueryReport report, String text) {
		return report.statements().stream()
				.filter(s -> s.maskedText() != null && s.maskedText().strip().equals(text)).findFirst()
				.orElseThrow(() -> new AssertionError(text + " not in "
						+ report.statements().stream().map(SlowQueryStatement::maskedText).toList()));
	}

	private static OracleDataSource dataSource(GenericContainer<?> container, String service, String user)
			throws SQLException {
		OracleDataSource dataSource = new OracleDataSource();
		dataSource.setURL("jdbc:oracle:thin:@//" + container.getHost() + ":" + container.getMappedPort(1521) + "/"
				+ service);
		dataSource.setUser(user);
		dataSource.setPassword(PASSWORD);
		return dataSource;
	}
}
