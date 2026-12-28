/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.slowquery.ReportSlowQueriesCommand;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;
import dev.sqlapp.data.db.slowquery.StatementMatchKind;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

/**
 * Docker integration tests for SQL Server Query Store slow query reporting on
 * SQL Server 2017 to 2025, including encrypted, dropped and recreated modules,
 * aborted and failed executions, and logins with and without
 * {@code VIEW DEFINITION}.
 */
class SqlServerSlowQueryDockerTest {

	@TempDir
	Path tempDir;

	@ParameterizedTest
	@ValueSource(strings = { "mcr.microsoft.com/mssql/server:2017-latest",
			"mcr.microsoft.com/mssql/server:2019-latest", "mcr.microsoft.com/mssql/server:2022-latest",
			"mcr.microsoft.com/mssql/server:2025-latest" })
	void reportsQueryStoreAndVerifiesPrivilegesEncryptedAndDroppedModules(String image) throws Exception {
		boolean is2022OrLater = image.contains("2022") || image.contains("2025");
		String dbPrivilege = is2022OrLater ? "VIEW DATABASE PERFORMANCE STATE" : "VIEW DATABASE STATE";

		try (MSSQLServerContainer container = new MSSQLServerContainer(image).acceptLicense()) {
			container.start();
			String dbName = "SQ_TEST_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
			try (Connection master = container.createConnection(""); Statement st = master.createStatement()) {
				st.execute("CREATE DATABASE [" + dbName + "]");
				st.execute("ALTER DATABASE [" + dbName + "] SET QUERY_STORE = OFF");
			}

			SQLServerDataSource saDs = dataSource(container, dbName, container.getUsername(), container.getPassword());

			// 1. Query Store OFF must fail with actionable statement and write no report
			Path offJson = tempDir.resolve(dbName + "-off.json");
			ReportSlowQueriesCommand offCmd = new ReportSlowQueriesCommand();
			offCmd.setDataSource(saDs);
			offCmd.setReportFile(offJson.toFile());
			CommandException offEx = assertThrows(CommandException.class, offCmd::run);
			assertTrue(offEx.getMessage().contains("ALTER DATABASE CURRENT SET QUERY_STORE = ON;"));
			assertFalse(Files.exists(offJson));

			// 2. Enable Query Store, create normal, encrypted and dropped procedures, and create test logins
			try (Connection conn = saDs.getConnection(); Statement st = conn.createStatement()) {
				st.execute("ALTER DATABASE CURRENT SET QUERY_STORE = ON "
						+ "(OPERATION_MODE = READ_WRITE, QUERY_CAPTURE_MODE = ALL)");
				st.execute("CREATE TABLE dbo.orders (id int PRIMARY KEY, note nvarchar(100))");
				st.execute("INSERT INTO dbo.orders VALUES (1, N'SECRET_SS_NOTE_001'), (2, N'SECRET_SS_NOTE_002')");
				st.execute("CREATE PROCEDURE dbo.usp_find_order @id int AS BEGIN SELECT id, note FROM dbo.orders WHERE id = @id; END");
				st.execute("CREATE PROCEDURE dbo.usp_encrypted WITH ENCRYPTION AS BEGIN SELECT COUNT(*) FROM dbo.orders WHERE note = N'SECRET_ENC_001'; END");
				st.execute("CREATE PROCEDURE dbo.usp_dropped AS BEGIN SELECT MAX(id) FROM dbo.orders; END");

				st.execute("SELECT id, note FROM dbo.orders WHERE note = N'SECRET_SS_NOTE_001' AND id = 1");
				st.execute("SELECT id, note FROM dbo.orders WHERE note = N'SECRET_SS_NOTE_002' AND id = 2");
				st.execute("EXEC dbo.usp_find_order @id = 1");
				st.execute("EXEC dbo.usp_encrypted");
				st.execute("EXEC dbo.usp_dropped");
				st.execute("EXEC sp_query_store_flush_db");

				// Drop usp_dropped and usp_encrypted after flushing stats to test dropped & dropped-encrypted modules
				st.execute("DROP PROCEDURE dbo.usp_dropped");

				st.execute("CREATE LOGIN sq_dbonly WITH PASSWORD = 'UserPass123!', CHECK_POLICY = OFF");
				st.execute("CREATE USER sq_dbonly FOR LOGIN sq_dbonly");
				st.execute("GRANT " + dbPrivilege + " TO sq_dbonly");

				st.execute("CREATE LOGIN sq_withdef WITH PASSWORD = 'UserPass123!', CHECK_POLICY = OFF");
				st.execute("CREATE USER sq_withdef FOR LOGIN sq_withdef");
				st.execute("GRANT " + dbPrivilege + " TO sq_withdef");
				st.execute("GRANT VIEW DEFINITION TO sq_withdef");

				st.execute("CREATE LOGIN sq_nopriv WITH PASSWORD = 'UserPass123!', CHECK_POLICY = OFF");
				st.execute("CREATE USER sq_nopriv FOR LOGIN sq_nopriv");
			}

			// 3. Report as sa: normal proc resolved, encrypted proc marked ENCRYPTED, dropped proc unresolved
			Path jsonFile = tempDir.resolve(dbName + "-sa.json");
			Path htmlFile = tempDir.resolve(dbName + "-sa.html");
			ReportSlowQueriesCommand cmd = new ReportSlowQueriesCommand();
			cmd.setDataSource(saDs);
			cmd.setReportFile(jsonFile.toFile());
			cmd.setHtmlReportFile(htmlFile.toFile());
			cmd.run();

			SlowQueryReport report = cmd.getReport();
			assertNotNull(report);
			assertEquals(SlowQuerySource.QUERY_STORE, report.source());
			assertEquals(SlowQueryAggregation.INTERVAL, report.aggregation());
			assertEquals("READ_WRITE", report.sourceDetails().get("actualState"));
			assertEquals("ALL", report.sourceDetails().get("queryCaptureMode"));
			assertFalse(report.complete());
			assertTrue(report.incompleteReasons().stream().anyMatch(r -> r.contains("unresolved modules")));
			assertTrue(report.incompleteReasons().stream().anyMatch(r -> r.contains("encrypted modules")));
			assertTrue(report.statements().stream()
					.anyMatch(s -> s.module() != null && "dbo.usp_find_order".equals(s.module().displayName())));

			SlowQueryStatement encStmt = report.statements().stream()
					.filter(s -> s.module() != null && "dbo.usp_encrypted".equals(s.module().displayName()))
					.findFirst().orElseThrow();
			assertEquals(StatementTextStatus.ENCRYPTED, encStmt.textStatus());
			assertNull(encStmt.maskedText());

			assertTrue(report.statements().stream()
					.anyMatch(s -> s.module() != null && !s.module().resolved()),
					"dropped procedure must remain as an unresolved module");

			String json = Files.readString(jsonFile, StandardCharsets.UTF_8);
			String html = Files.readString(htmlFile, StandardCharsets.UTF_8);
			assertFalse(json.contains("SECRET_SS_NOTE_001"));
			assertFalse(json.contains("SECRET_SS_NOTE_002"));
			assertFalse(json.contains("Encrypted Text"));
			assertFalse(html.contains("SECRET_SS_NOTE_001"));
			assertFalse(html.contains("SECRET_SS_NOTE_002"));
			assertFalse(html.contains("Encrypted Text"));

			// 4. Login with only VIEW DATABASE [PERFORMANCE] STATE (no VIEW DEFINITION):
			//    module names cannot be resolved, report is incomplete, and encrypted proc is STILL ENCRYPTED
			SQLServerDataSource dbOnlyDs = dataSource(container, dbName, "sq_dbonly", "UserPass123!");
			Path dbOnlyJson = tempDir.resolve(dbName + "-dbonly.json");
			ReportSlowQueriesCommand dbOnlyCmd = new ReportSlowQueriesCommand();
			dbOnlyCmd.setDataSource(dbOnlyDs);
			dbOnlyCmd.setReportFile(dbOnlyJson.toFile());
			dbOnlyCmd.run();

			SlowQueryReport dbOnlyReport = dbOnlyCmd.getReport();
			assertFalse(dbOnlyReport.complete());
			assertTrue(dbOnlyReport.incompleteReasons().stream().anyMatch(r -> r.contains("unresolved modules")));
			assertTrue(dbOnlyReport.statements().stream().anyMatch(s -> s.textStatus() == StatementTextStatus.ENCRYPTED),
					"encrypted module must still be detected via is_part_of_encrypted_module without VIEW DEFINITION");
			assertTrue(dbOnlyReport.statements().stream()
					.noneMatch(s -> s.maskedText() != null && s.maskedText().contains("Encrypted Text")));

			// 5. Login with VIEW DATABASE [PERFORMANCE] STATE + VIEW DEFINITION resolves dbo.usp_find_order
			SQLServerDataSource withDefDs = dataSource(container, dbName, "sq_withdef", "UserPass123!");
			Path withDefJson = tempDir.resolve(dbName + "-withdef.json");
			ReportSlowQueriesCommand withDefCmd = new ReportSlowQueriesCommand();
			withDefCmd.setDataSource(withDefDs);
			withDefCmd.setReportFile(withDefJson.toFile());
			withDefCmd.run();

			assertTrue(withDefCmd.getReport().statements().stream()
					.anyMatch(s -> s.module() != null && "dbo.usp_find_order".equals(s.module().displayName())));

			// 6. Drop encrypted procedure and verify it is STILL detected as ENCRYPTED
			try (Connection conn = saDs.getConnection(); Statement st = conn.createStatement()) {
				st.execute("DROP PROCEDURE dbo.usp_encrypted");
			}
			Path droppedEncJson = tempDir.resolve(dbName + "-dropped-enc.json");
			ReportSlowQueriesCommand droppedEncCmd = new ReportSlowQueriesCommand();
			droppedEncCmd.setDataSource(saDs);
			droppedEncCmd.setReportFile(droppedEncJson.toFile());
			droppedEncCmd.run();
			assertTrue(droppedEncCmd.getReport().statements().stream()
					.anyMatch(s -> s.textStatus() == StatementTextStatus.ENCRYPTED),
					"dropped encrypted module must still be detected as ENCRYPTED");
			assertTrue(droppedEncCmd.getReport().statements().stream()
					.noneMatch(s -> s.maskedText() != null && s.maskedText().contains("Encrypted Text")));

			// 7. Login without privileges fails instead of returning 0 rows
			SQLServerDataSource noPrivDs = dataSource(container, dbName, "sq_nopriv", "UserPass123!");
			Path noPrivJson = tempDir.resolve(dbName + "-nopriv.json");
			ReportSlowQueriesCommand noPrivCmd = new ReportSlowQueriesCommand();
			noPrivCmd.setDataSource(noPrivDs);
			noPrivCmd.setReportFile(noPrivJson.toFile());
			CommandException noPrivEx = assertThrows(CommandException.class, noPrivCmd::run);
			assertTrue(noPrivEx.getMessage().contains("VIEW DATABASE"));
			assertFalse(Files.exists(noPrivJson));

			// 8. Query Store READ_ONLY succeeds with complete=false
			try (Connection conn = saDs.getConnection(); Statement st = conn.createStatement()) {
				st.execute("ALTER DATABASE CURRENT SET QUERY_STORE (OPERATION_MODE = READ_ONLY)");
			}
			Path roJson = tempDir.resolve(dbName + "-ro.json");
			ReportSlowQueriesCommand roCmd = new ReportSlowQueriesCommand();
			roCmd.setDataSource(saDs);
			roCmd.setReportFile(roJson.toFile());
			roCmd.run();
			assertFalse(roCmd.getReport().complete());
			assertEquals("READ_ONLY", roCmd.getReport().sourceDetails().get("actualState"));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mcr.microsoft.com/mssql/server:2017-latest",
			"mcr.microsoft.com/mssql/server:2019-latest", "mcr.microsoft.com/mssql/server:2022-latest",
			"mcr.microsoft.com/mssql/server:2025-latest" })
	void comparesOnlyIntervalsAfterTheBaseline(String image) throws Exception {
		try (MSSQLServerContainer container = new MSSQLServerContainer(image).acceptLicense()) {
			container.start();
			try (Connection master = container.createConnection(""); Statement st = master.createStatement()) {
				st.execute("CREATE DATABASE SQ_COMPARE");
			}
			SQLServerDataSource ds = dataSource(container, "SQ_COMPARE", container.getUsername(),
					container.getPassword());
			Path baselineJson = tempDir.resolve("baseline.json");
			Path currentJson = tempDir.resolve("current.json");
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				st.execute("ALTER DATABASE CURRENT SET QUERY_STORE = ON (OPERATION_MODE = READ_WRITE, "
						+ "QUERY_CAPTURE_MODE = ALL, INTERVAL_LENGTH_MINUTES = 1)");
				st.execute("CREATE TABLE dbo.orders (id int PRIMARY KEY)");
				st.execute("CREATE PROCEDURE dbo.usp_count AS BEGIN SELECT COUNT(*) FROM dbo.orders; END");

				// Keep the baseline and the first comparison inside one interval
				waitForSecondOfMinute(st, 0, 35);
				long before = executeUntilRecorded(conn, "dbo.usp_count", Instant.EPOCH);
				ReportSlowQueriesCommand baseline = new ReportSlowQueriesCommand();
				baseline.setDataSource(ds);
				baseline.setReportFile(baselineJson.toFile());
				baseline.run();
				assertEquals(before, countExecutions(baseline.getReport(), "dbo.usp_count"));
				Instant baselineEnd = baseline.getReport().periodEnd();

				ReportSlowQueriesCommand tooEarly = new ReportSlowQueriesCommand();
				tooEarly.setDataSource(ds);
				tooEarly.setBaselineReportFile(baselineJson.toFile());
				tooEarly.setReportFile(currentJson.toFile());
				CommandException ex = assertThrows(CommandException.class, tooEarly::run);
				assertTrue(ex.getMessage().contains("No Query Store interval"), ex.getMessage());
				assertFalse(Files.exists(currentJson));

				waitForNextMinute(st);
				long after = executeUntilRecorded(conn, "dbo.usp_count", baselineEnd);
				assertEquals(before + after, recordedExecutions(conn, "dbo.usp_count", Instant.EPOCH));
				ReportSlowQueriesCommand current = new ReportSlowQueriesCommand();
				current.setDataSource(ds);
				current.setBaselineReportFile(baselineJson.toFile());
				current.setReportFile(currentJson.toFile());
				current.run();

				assertTrue(current.getComparison().sameDatabase());
				assertFalse(current.getReport().periodStart().isBefore(baselineEnd));
				assertEquals(after, countExecutions(current.getReport(), "dbo.usp_count"), "baseline executions must not be counted again");
				SlowQueryStatementComparison compared = current.getComparison().statements().stream()
						.filter(s -> s.module() != null && "dbo.usp_count".equals(s.module().displayName()))
						.findFirst().orElseThrow();
				assertEquals(StatementMatchKind.MATCHED_BY_IDENTIFIER, compared.matchKind());
				assertEquals(before, compared.baselineExecutions());
				assertEquals(after, compared.currentExecutions());
			}
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mcr.microsoft.com/mssql/server:2017-latest",
			"mcr.microsoft.com/mssql/server:2019-latest", "mcr.microsoft.com/mssql/server:2022-latest",
			"mcr.microsoft.com/mssql/server:2025-latest" })
	void countsAbortedAndFailedExecutions(String image) throws Exception {
		try (MSSQLServerContainer container = new MSSQLServerContainer(image).acceptLicense()) {
			container.start();
			SQLServerDataSource ds = createDatabase(container, "SQ_ABORTED", 60);
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				st.execute("CREATE TABLE dbo.numbers (id int PRIMARY KEY)");
				st.execute("INSERT INTO dbo.numbers SELECT TOP (5000) ROW_NUMBER() OVER (ORDER BY (SELECT 1)) "
						+ "FROM sys.all_columns a CROSS JOIN sys.all_columns b");
				st.execute("CREATE PROCEDURE dbo.usp_slow @max int AS BEGIN SELECT COUNT_BIG(*) FROM dbo.numbers a "
						+ "CROSS JOIN dbo.numbers b CROSS JOIN dbo.numbers c "
						+ "WHERE a.id <= @max AND b.id <= @max AND c.id <= @max AND (a.id * b.id + c.id) % 7 = 3; END");
				st.execute("CREATE PROCEDURE dbo.usp_divide @id int AS BEGIN "
						+ "SELECT SUM(100 / (id - @id)) FROM dbo.numbers; END");
				executeUntilRecorded(conn, "dbo.usp_slow 5", "dbo.usp_slow", Instant.EPOCH);
				executeUntilRecorded(conn, "dbo.usp_divide -1", "dbo.usp_divide", Instant.EPOCH);

				// The client gives up after one second, like an application with a query timeout
				try (Statement impatient = conn.createStatement()) {
					impatient.setQueryTimeout(1);
					for (int i = 0; i < 2; i++) {
						assertThrows(SQLTimeoutException.class, () -> impatient.execute("EXEC dbo.usp_slow 5000"));
					}
				}
				for (int i = 0; i < 3; i++) {
					SQLException e = assertThrows(SQLException.class, () -> {
						try (Statement failing = conn.createStatement();
								ResultSet rs = failing.executeQuery("EXEC dbo.usp_divide 1")) {
							rs.next();
						}
					});
					assertEquals(8134, e.getErrorCode(), "divide by zero");
				}
				st.execute("EXEC sp_query_store_flush_db");
				long slowRecorded = recordedExecutions(conn, "dbo.usp_slow", Instant.EPOCH);
				long divideRecorded = recordedExecutions(conn, "dbo.usp_divide", Instant.EPOCH);

				SlowQueryReport report = report(ds, tempDir.resolve("aborted.json"), null).getReport();
				SlowQueryStatement slow = statementOf(report, "dbo.usp_slow");
				assertEquals(slowRecorded, slow.executions(), "aborted executions are part of the executions");
				assertEquals(2L, slow.abortedExecutions());
				assertEquals(0L, slow.failedExecutions());
				assertTrue(slow.totalTimeMs() >= 1800, "the time of aborted executions counts: " + slow);
				assertTrue(slow.maxTimeMs() >= 900 && slow.maxTimeMs() <= slow.totalTimeMs(), slow.toString());
				assertEquals(slow.totalTimeMs() / slowRecorded, slow.meanTimeMs(), 0.001);
				assertEquals("dbo.usp_slow", report.statements().get(0).module().displayName(),
						"a statement that times out is the slowest one");

				SlowQueryStatement divide = statementOf(report, "dbo.usp_divide");
				assertEquals(divideRecorded, divide.executions());
				assertEquals(0L, divide.abortedExecutions());
				assertEquals(3L, divide.failedExecutions());
			}
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mcr.microsoft.com/mssql/server:2017-latest",
			"mcr.microsoft.com/mssql/server:2019-latest", "mcr.microsoft.com/mssql/server:2022-latest",
			"mcr.microsoft.com/mssql/server:2025-latest" })
	void comparesModulesThatWereDroppedAndCreatedAgain(String image) throws Exception {
		try (MSSQLServerContainer container = new MSSQLServerContainer(image).acceptLicense()) {
			container.start();
			SQLServerDataSource ds = createDatabase(container, "SQ_RECREATED", 1);
			Path baselineJson = tempDir.resolve("recreated-baseline.json");
			try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
				String create = "CREATE PROCEDURE dbo.usp_count AS BEGIN SELECT COUNT(*) FROM dbo.orders; END";
				st.execute("CREATE TABLE dbo.orders (id int PRIMARY KEY)");
				st.execute(create);
				long before = executeUntilRecorded(conn, "dbo.usp_count", Instant.EPOCH);
				Instant baselineEnd = report(ds, baselineJson, null).getReport().periodEnd();

				long oldId = objectId(st, "dbo.usp_count");
				st.execute("DROP PROCEDURE dbo.usp_count");
				st.execute(create);
				assertNotEquals(oldId, objectId(st, "dbo.usp_count"));
				waitForNextMinute(st);
				long after = executeUntilRecorded(conn, "dbo.usp_count", baselineEnd);

				// One window over both: the old module has no name any more and stays separate
				SlowQueryReport both = report(ds, tempDir.resolve("recreated-both.json"), null).getReport();
				SlowQueryStatement created = statementOf(both, "dbo.usp_count");
				assertEquals(after, created.executions());
				List<SlowQueryStatement> dropped = both.statements().stream()
						.filter(s -> s.module() != null && !s.module().resolved()).toList();
				assertEquals(1, dropped.size(), both.statements().toString());
				assertEquals(before, dropped.get(0).executions());
				assertEquals(created.identifier(), dropped.get(0).identifier());
				assertEquals(Long.toString(oldId), dropped.get(0).module().unresolvedObjectId());
				assertFalse(both.complete());

				// A comparison finds the module by its name, although the object_id changed
				ReportSlowQueriesCommand current = report(ds, tempDir.resolve("recreated-current.json"), baselineJson);
				List<SlowQueryStatementComparison> compared = current.getComparison().statements().stream()
						.filter(s -> s.module() != null && "dbo.usp_count".equals(s.module().displayName())).toList();
				assertEquals(1, compared.size(), compared.toString());
				assertEquals(StatementMatchKind.MATCHED_BY_IDENTIFIER, compared.get(0).matchKind());
				assertEquals(before, compared.get(0).baselineExecutions());
				assertEquals(after, compared.get(0).currentExecutions());
			}
		}
	}

	private static SQLServerDataSource createDatabase(MSSQLServerContainer container, String dbName,
			int intervalMinutes) throws SQLException {
		try (Connection master = container.createConnection(""); Statement st = master.createStatement()) {
			st.execute("CREATE DATABASE " + dbName);
			st.execute("ALTER DATABASE " + dbName + " SET QUERY_STORE = ON (OPERATION_MODE = READ_WRITE, "
					+ "QUERY_CAPTURE_MODE = ALL, INTERVAL_LENGTH_MINUTES = " + intervalMinutes + ")");
		}
		return dataSource(container, dbName, container.getUsername(), container.getPassword());
	}

	private static long executeUntilRecorded(Connection conn, String procedure, Instant from) throws SQLException {
		return executeUntilRecorded(conn, procedure, procedure, from);
	}

	/**
	 * Runs the procedure until Query Store holds some executions of it. Query Store
	 * of a new database can leave out executions, so the number that it recorded is
	 * the expected value, not the number of calls.
	 */
	private static long executeUntilRecorded(Connection conn, String call, String procedure, Instant from)
			throws SQLException {
		try (Statement st = conn.createStatement()) {
			for (int attempt = 0; attempt < 20; attempt++) {
				for (int i = 0; i < 5; i++) {
					st.execute("EXEC " + call);
				}
				st.execute("EXEC sp_query_store_flush_db");
				long recorded = recordedExecutions(conn, procedure, from);
				if (recorded > 0) {
					return recorded;
				}
			}
		}
		throw new AssertionError("Query Store recorded no execution");
	}

	/** Executions of the procedure in the intervals that start at or after {@code from}. */
	private static long recordedExecutions(Connection conn, String procedure, Instant from) throws SQLException {
		try (PreparedStatement ps = conn.prepareStatement("SELECT COALESCE(SUM(rs.count_executions), 0) "
				+ "FROM sys.query_store_runtime_stats rs "
				+ "JOIN sys.query_store_runtime_stats_interval i "
				+ "ON i.runtime_stats_interval_id = rs.runtime_stats_interval_id "
				+ "JOIN sys.query_store_plan p ON p.plan_id = rs.plan_id "
				+ "JOIN sys.query_store_query q ON q.query_id = p.query_id "
				+ "WHERE q.object_id = OBJECT_ID(?) AND i.start_time >= ?")) {
			ps.setString(1, procedure);
			ps.setObject(2, from.atOffset(ZoneOffset.UTC));
			try (ResultSet rs = ps.executeQuery()) {
				rs.next();
				return rs.getLong(1);
			}
		}
	}

	private static long countExecutions(SlowQueryReport report, String procedure) {
		return report.statements().stream()
				.filter(s -> s.module() != null && procedure.equals(s.module().displayName()))
				.mapToLong(SlowQueryStatement::executions).sum();
	}

	private static SlowQueryStatement statementOf(SlowQueryReport report, String procedure) {
		List<SlowQueryStatement> found = report.statements().stream()
				.filter(s -> s.module() != null && procedure.equals(s.module().displayName())).toList();
		assertEquals(1, found.size(), procedure + ": " + report.statements());
		return found.get(0);
	}

	private static ReportSlowQueriesCommand report(SQLServerDataSource ds, Path file, Path baseline) {
		ReportSlowQueriesCommand command = new ReportSlowQueriesCommand();
		command.setDataSource(ds);
		command.setReportFile(file.toFile());
		if (baseline != null) {
			command.setBaselineReportFile(baseline.toFile());
		}
		command.run();
		return command;
	}

	private static long objectId(Statement st, String procedure) throws SQLException {
		try (ResultSet rs = st.executeQuery("SELECT OBJECT_ID('" + procedure + "')")) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private static int secondOfMinute(Statement st) throws SQLException {
		try (ResultSet rs = st.executeQuery("SELECT DATEPART(second, SYSUTCDATETIME())")) {
			rs.next();
			return rs.getInt(1);
		}
	}

	private static void waitForSecondOfMinute(Statement st, int from, int to) throws Exception {
		int second = secondOfMinute(st);
		while (second < from || second > to) {
			Thread.sleep(500);
			second = secondOfMinute(st);
		}
	}

	private static void waitForNextMinute(Statement st) throws Exception {
		int previous = secondOfMinute(st);
		int second = previous;
		while (second >= previous) {
			previous = second;
			Thread.sleep(500);
			second = secondOfMinute(st);
		}
	}

	private static SQLServerDataSource dataSource(MSSQLServerContainer container, String dbName, String user,
			String password) {
		SQLServerDataSource ds = new SQLServerDataSource();
		ds.setURL(container.getJdbcUrl() + ";databaseName=" + dbName);
		ds.setUser(user);
		ds.setPassword(password);
		return ds;
	}
}
