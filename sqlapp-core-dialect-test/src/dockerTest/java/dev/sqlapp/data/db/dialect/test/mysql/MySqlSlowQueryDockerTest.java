/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mysql;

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
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mysql.MySQLContainer;

import com.mysql.cj.jdbc.MysqlDataSource;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.slowquery.ReportSlowQueriesCommand;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;

/** Slow query report on real MySQL servers. */
class MySqlSlowQueryDockerTest {

	private static final String TIME = "SELECT `id` FROM `orders` WHERE `note` = ?";

	@TempDir
	Path tempDir;

	@ParameterizedTest
	@ValueSource(strings = { "mysql:5.7", "mysql:8.0", "mysql:8.4", "mysql:9" })
	void reportsAndCompares(String image) throws Exception {
		try (MySQLContainer container = new MySQLContainer(image).withEnv("TZ", "Asia/Tokyo")) {
			container.start();
			MysqlDataSource root = dataSource(container, "root", "shop");
			try (Connection connection = dataSource(container, "root", "").getConnection();
					Statement statement = connection.createStatement()) {
				statement.execute("CREATE DATABASE shop");
				statement.execute("CREATE DATABASE other");
				statement.execute("CREATE TABLE shop.orders (id int PRIMARY KEY, note varchar(50))");
				statement.execute("CREATE TABLE other.orders (id int PRIMARY KEY, note varchar(50))");
				statement.execute("CREATE USER monitor IDENTIFIED BY 'Monitor_1'");
				statement.execute("GRANT SELECT ON shop.* TO monitor");
				statement.execute("TRUNCATE performance_schema.events_statements_summary_by_digest");
			}
			Instant before = Instant.now().minusSeconds(120);
			runOrders(root, 5);
			runOrders(dataSource(container, "root", "other"), 2);
			try (Connection connection = root.getConnection(); Statement statement = connection.createStatement()) {
				statement.execute("INSERT INTO orders VALUES (1, 'SECRET_MY_001')");
				assertThrows(SQLException.class, () -> statement.execute("INSERT INTO orders VALUES (1, 'SECRET_MY_001')"));
				statement.execute("SELECT SLEEP(0.2)");
			}

			// 1. Report of the connected database only
			ReportSlowQueriesCommand baseline = command(root, "baseline");
			baseline.setHtmlReportFile(tempDir.resolve("baseline.html").toFile());
			baseline.run();
			SlowQueryReport report = baseline.getReport();
			assertEquals(SlowQuerySource.EVENTS_STATEMENTS_SUMMARY_BY_DIGEST, report.source());
			assertEquals(SlowQueryAggregation.CUMULATIVE, report.aggregation());
			assertTrue(report.complete(), report.incompleteReasons().toString());
			assertTrue(report.periodStart().isAfter(before) && !report.periodStart().isAfter(report.reportedAt()),
					report.periodStart() + " in the time zone of the server");
			assertEquals(5L, statement(report, TIME).executions());
			SlowQueryStatement insert = statement(report, "INSERT INTO `orders` VALUES (...)");
			assertEquals(2L, insert.executions());
			assertEquals(1L, insert.failedExecutions());
			assertNull(insert.totalCpuTimeMs(), "CPU time is not collected by default");
			assertTrue(statement(report, "SELECT `SLEEP` (?)").totalTimeMs() >= 190.0);
			for (String file : new String[] { "baseline.json", "baseline.html" }) {
				String text = Files.readString(tempDir.resolve(file), StandardCharsets.UTF_8);
				assertFalse(text.contains("SECRET_MY"), file);
				assertFalse(text.contains("by Logical Reads"), "MySQL has no logical reads");
			}

			// 2. The baseline is subtracted
			runOrders(root, 3);
			SlowQueryStatementComparison grown = compare(root);
			assertEquals(3L, grown.currentExecutions());
			assertFalse(grown.resetOccurred());

			// 3. After a truncation the values are used as they are, even when they are higher
			Thread.sleep(1100); // FIRST_SEEN of 5.7 has no fraction
			try (Connection connection = root.getConnection(); Statement statement = connection.createStatement()) {
				statement.execute("TRUNCATE performance_schema.events_statements_summary_by_digest");
			}
			runOrders(root, 9);
			SlowQueryStatementComparison again = compare(root);
			assertTrue(again.resetOccurred());
			assertEquals(9L, again.currentExecutions());

			// 4. Another database of the same server is not subtracted
			ReportSlowQueriesCommand other = command(dataSource(container, "root", "other"), "other");
			other.setBaselineReportFile(tempDir.resolve("baseline.json").toFile());
			other.run();
			assertFalse(other.getComparison().sameDatabase());

			// 5. Errors name the action, and the grant of the message is sufficient
			MysqlDataSource monitor = dataSource(container, "monitor", "shop");
			monitor.setPassword("Monitor_1");
			assertFails(command(monitor, "denied"), "GRANT SELECT ON performance_schema.*");
			assertFails(command(dataSource(container, "root", ""), "nodb"), "No database is selected");
			ReportSlowQueriesCommand window = command(root, "window");
			window.setWindow(Duration.ofHours(1));
			assertFails(window, "window");
			try (Connection connection = root.getConnection(); Statement statement = connection.createStatement()) {
				statement.execute("GRANT SELECT ON performance_schema.* TO monitor");
				command(monitor, "granted").run();
				if (connection.getMetaData().getDatabaseMajorVersion() >= 8) {
					statement.execute("UPDATE performance_schema.setup_consumers SET ENABLED = 'YES' "
							+ "WHERE NAME = 'events_statements_cpu'");
					runOrders(root, 1);
					ReportSlowQueriesCommand cpu = command(root, "cpu");
					cpu.run();
					assertNotNull(statement(cpu.getReport(), TIME).totalCpuTimeMs());
				}
				// 6. Statements prepared on the server have no digest, which the report says
				MysqlDataSource serverSide = dataSource(container, "root", "shop");
				serverSide.setUseServerPrepStmts(true);
				try (Connection binary = serverSide.getConnection();
						PreparedStatement prepared = binary.prepareStatement("SELECT id FROM orders WHERE note <> ?")) {
					for (int i = 0; i < 6; i++) {
						prepared.setString(1, "SECRET_MY_P");
						prepared.execute();
					}
				}
				ReportSlowQueriesCommand missing = command(root, "missing");
				missing.run();
				assertFalse(missing.getReport().complete());
				assertTrue(missing.getReport().incompleteReasons().getFirst().contains(": 6 execution(s)"),
						missing.getReport().incompleteReasons().toString());
				statement.execute("UPDATE performance_schema.setup_consumers SET ENABLED = 'NO' "
						+ "WHERE NAME = 'statements_digest'");
			}
			assertFails(command(root, "off"), "statements_digest is off");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mysql:5.7", "mysql:8.4" })
	void reportsDigestsThatDidNotFit(String image) throws Exception {
		try (MySQLContainer container = new MySQLContainer(image)
				.withCommand("--performance-schema-digests-size=20")) {
			container.start();
			MysqlDataSource root = dataSource(container, "root", container.getDatabaseName());
			try (Connection connection = root.getConnection(); Statement statement = connection.createStatement()) {
				statement.execute("TRUNCATE performance_schema.events_statements_summary_by_digest");
				for (int i = 0; i < 40; i++) {
					statement.execute("SELECT 1 AS c" + i);
				}
			}
			ReportSlowQueriesCommand full = command(root, "full");
			full.run();
			assertFalse(full.getReport().complete());
			assertTrue(full.getReport().incompleteReasons().getFirst().contains("performance_schema_digests_size=20"));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mysql:8.4" })
	void failsWhenThePerformanceSchemaIsOff(String image) throws Exception {
		try (MySQLContainer container = new MySQLContainer(image).withCommand("--performance-schema=OFF")) {
			container.start();
			assertFails(command(dataSource(container, "root", container.getDatabaseName()), "ps-off"),
					"performance_schema=ON");
		}
	}

	/** Runs as text and as a statement prepared by the driver, which have the same digest. */
	private static void runOrders(MysqlDataSource dataSource, int times) throws SQLException {
		try (Connection connection = dataSource.getConnection()) {
			try (Statement statement = connection.createStatement()) {
				for (int i = 1; i < times; i++) {
					statement.execute("SELECT id FROM orders WHERE note = 'SECRET_MY_" + i + "'");
				}
			}
			try (PreparedStatement prepared = connection.prepareStatement("SELECT id FROM orders WHERE note = ?")) {
				prepared.setString(1, "SECRET_MY_P");
				prepared.execute();
			}
		}
	}

	private SlowQueryStatementComparison compare(MysqlDataSource dataSource) {
		ReportSlowQueriesCommand command = command(dataSource, "compared");
		command.setBaselineReportFile(tempDir.resolve("baseline.json").toFile());
		command.run();
		assertTrue(command.getComparison().sameDatabase());
		return command.getComparison().statements().stream()
				.filter(s -> s.maskedText() != null && s.maskedText().strip().equals(TIME)).findFirst().orElseThrow();
	}

	private void assertFails(ReportSlowQueriesCommand command, String message) {
		CommandException e = assertThrows(CommandException.class, command::run);
		assertTrue(e.getMessage().contains(message), e.getMessage());
		assertFalse(command.getReportFile().exists());
	}

	private ReportSlowQueriesCommand command(MysqlDataSource dataSource, String name) {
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

	private static MysqlDataSource dataSource(MySQLContainer container, String user, String database) {
		MysqlDataSource dataSource = new MysqlDataSource();
		dataSource.setURL(container.getJdbcUrl().replace("/" + container.getDatabaseName(), "/" + database));
		dataSource.setUser(user);
		dataSource.setPassword(container.getPassword());
		return dataSource;
	}
}
