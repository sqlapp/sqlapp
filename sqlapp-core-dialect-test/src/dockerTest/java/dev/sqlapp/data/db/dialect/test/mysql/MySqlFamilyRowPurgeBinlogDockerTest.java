/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mysql.MySQLContainer;

import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * The binary log of row purge on MySQL 8.4 and MariaDB 10.5 and 11.4 with
 * {@code binlog_format=MIXED}: the server logs the unordered
 * {@code DELETE ... LIMIT} of each batch as row events, which replicas apply to
 * the same rows, and a session in {@code STATEMENT} format is refused. See
 * {@code docs/gradle-plugin/row-purge.md}.
 */
class MySqlFamilyRowPurgeBinlogDockerTest {

	@TempDir
	Path directory;

	private static JdbcDatabaseContainer<?> container(String image) {
		String[] logging = { "--log-bin=sqlapp-bin", "--binlog-format=MIXED", "--server-id=1" };
		if (image.startsWith("mariadb")) {
			return new MariaDBContainer(image).withUrlParam("sslMode", "disable").withCommand(logging);
		}
		return new MySQLContainer(image).withCommand(logging);
	}

	@ParameterizedTest
	@ValueSource(strings = { "mysql:8.4", "mariadb:10.5", "mariadb:11.4" })
	void mixedFormatLogsEachBatchAsRowEventsAndStatementFormatIsRefused(String image) throws Exception {
		try (JdbcDatabaseContainer<?> container = container(image)) {
			container.start();
			// root, to read the binary log and to set a session binlog_format
			RowPurgeDockerScenarios db = new RowPurgeDockerScenarios(
					RowPurgeDockerScenarios.dataSource(
							() -> DriverManager.getConnection(container.getJdbcUrl(), "root", container.getPassword())),
					Files.createTempDirectory(directory, "binlog"), false);
			db.execute("CREATE TABLE purge_1 (id bigint PRIMARY KEY, created_at datetime NOT NULL, "
					+ "status varchar(10) NOT NULL, INDEX purge_1_created (created_at))");
			db.insertRows("purge_1");

			String log = rotate(db);
			RowPurgeTableResult result = db.apply(db.policies("purge_1", ""), null);
			assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
			assertEquals(25, result.deletedRows());
			List<String[]> events = events(db, log);
			assertTrue(events.stream().anyMatch(e -> e[0].startsWith("Delete_rows")),
					"row events in " + describe(events));
			assertTrue(events.stream().noneMatch(e -> e[0].equals("Query") && e[1].toUpperCase().contains("DELETE")),
					"no DELETE statement in " + describe(events));

			db.execute("CREATE TABLE purge_2 (id bigint PRIMARY KEY, created_at datetime NOT NULL, "
					+ "status varchar(10) NOT NULL, INDEX purge_2_created (created_at))");
			db.insertRows("purge_2");
			RowPurgeDockerScenarios statementLogging = new RowPurgeDockerScenarios(
					RowPurgeDockerScenarios.withSession(db.dataSource(), connection -> {
						try (Statement statement = connection.createStatement()) {
							statement.execute("SET SESSION binlog_format = 'STATEMENT'");
						}
					}), db.directory(), false);
			statementLogging.assertRefused("purge_2", "purge_2", "", RowPurgePlanIssue.Code.UNSAFE_EXECUTION_SETTING);
		}
	}

	/** Starts a new binary log file and returns its name. */
	private static String rotate(RowPurgeDockerScenarios db) throws SQLException {
		db.execute("FLUSH BINARY LOGS");
		try (Connection connection = db.dataSource().getConnection();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SHOW BINARY LOGS")) {
			String last = null;
			while (rs.next()) {
				last = rs.getString(1);
			}
			return last;
		}
	}

	/** The type and the information of each event of {@code log}. */
	private static List<String[]> events(RowPurgeDockerScenarios db, String log) throws SQLException {
		List<String[]> events = new ArrayList<>();
		try (Connection connection = db.dataSource().getConnection();
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SHOW BINLOG EVENTS IN '" + log + "'")) {
			while (rs.next()) {
				events.add(new String[] { rs.getString("Event_type"), String.valueOf(rs.getString("Info")) });
			}
		}
		return events;
	}

	private static String describe(List<String[]> events) {
		return events.stream().map(e -> e[0] + ": " + e[1]).toList().toString();
	}
}
