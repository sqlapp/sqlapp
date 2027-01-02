/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.informix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.StatementTextMode;

/** Slow query report from the SQL trace. Disposable containers only. */
class InformixSlowQueryDockerTest {
	@ParameterizedTest
	@ValueSource(strings = { "ibmcom/informix-developer-database:12.10.FC12W1DE",
			"icr.io/informix/informix-developer-database:14.10.FC9W1DE",
			"icr.io/informix/informix-developer-database:15.0.1.0.3" })
	void reportsTracedStatements(String image) throws Exception {
		try (var container = new GenericContainer<>(image).withPrivilegedMode(true).withEnv("LICENSE", "accept")
				.withEnv("STORAGE", "local").withEnv("SIZE", "small").withExposedPorts(9088)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			String endpoint = "jdbc:informix-sqli://" + container.getHost() + ":" + container.getMappedPort(9088) + "/";
			createDatabase(endpoint);
			try (var admin = open(endpoint, "sysadmin"); var connection = open(endpoint, "slow_test")) {
				trace(admin, "'set sql tracing off'");
				var off = assertThrows(SlowQueryException.class, () -> read(connection, null, 1000));
				assertTrue(off.getMessage().contains("set sql tracing on"), off.getMessage());
				execute(connection, "CREATE TABLE slow_t (id INTEGER, v VARCHAR(20))");
				for (int i = 0; i < 300; i++) {
					execute(connection, "INSERT INTO slow_t VALUES (" + i + ", 'x')");
				}
				// A server that has just started runs many statements of its own
				trace(admin, "'set sql tracing on', 20000, 1, 'low', 'global'");
				for (int i = 0; i < 3; i++) {
					query(connection, "SELECT v FROM slow_t WHERE id = " + i + " AND v <> 'secret" + i + "'");
				}
				query(connection, "SELECT COUNT(*) FROM slow_t a, slow_t b WHERE a.id + b.id > 7");
				try (var statement = connection.prepareStatement("SELECT id FROM slow_t WHERE id = ?")) {
					for (int i = 0; i < 5; i++) {
						statement.setInt(1, i);
						try (var rs = statement.executeQuery()) {
							assertTrue(rs.next());
						}
					}
				}
				query(admin, "SELECT COUNT(*) FROM sysadmin:ph_task");
				// The interval ends before the current second
				Thread.sleep(1500);
				SlowQueryReport report = read(connection, null, 1000);
				var lookup = find(report, "AND v <>").orElseThrow(
						() -> new AssertionError(report.incompleteReasons() + " " + report.statements()));
				assertEquals(3, lookup.executions());
				assertEquals(0, lookup.failedExecutions());
				assertFalse(lookup.maskedText().contains("secret"), lookup.maskedText());
				var join = find(report, "slow_t b").orElseThrow();
				assertTrue(join.totalTimeMs() > lookup.meanTimeMs());
				assertTrue(join.totalLogicalReads() > 0);
				assertEquals(5, find(report, "SELECT id FROM slow_t").orElseThrow().executions());
				assertTrue(find(report, "ph_task").isEmpty());
				assertTrue(find(report, "syssqltrace").isEmpty());
				assertTrue(report.databaseIdentity().isComplete());
				assertEquals("slow_test", report.databaseIdentity().databaseName());
				assertTrue(report.incompleteReasons().stream().anyMatch(r -> r.contains("tracing began")));
				assertEquals(1, read(connection, null, 1).statements().size());

				Thread.sleep(3000);
				SlowQueryReport recent = read(connection, Duration.ofSeconds(1), 1000);
				assertTrue(find(recent, "AND v <>").isEmpty());
				assertTrue(recent.incompleteReasons().isEmpty(), recent.incompleteReasons().toString());

				// More statements than traces
				trace(admin, "'set sql tracing off'");
				trace(admin, "'set sql tracing on', 2000, 1, 'low', 'global'");
				for (int i = 0; i < 2100; i++) {
					query(connection, "SELECT id FROM slow_t WHERE id = " + i % 300);
				}
				Thread.sleep(1500);
				SlowQueryReport full = read(connection, null, 1000);
				assertTrue(full.incompleteReasons().stream().anyMatch(r -> r.contains("latest 2000")),
						full.incompleteReasons().toString());
				trace(admin, "'set sql tracing off'");
			}
		}
	}

	private static void trace(Connection admin, String arguments) throws SQLException {
		query(admin, "EXECUTE FUNCTION task(" + arguments + ")");
	}

	private static SlowQueryReport read(Connection connection, Duration window, int max) throws SQLException {
		return DialectResolver.getInstance().getDialect(connection).createSlowQueryReader().read(connection,
				new SlowQueryReadOptions(window, max, StatementTextMode.MASKED, Duration.ofSeconds(60)));
	}

	private static Optional<SlowQueryStatement> find(SlowQueryReport report, String text) {
		return report.statements().stream().filter(s -> s.maskedText() != null && s.maskedText().contains(text))
				.findFirst();
	}

	private static void createDatabase(String endpoint) throws Exception {
		SQLException last = null;
		for (int attempt = 0; attempt < 90; attempt++) {
			try (var setup = open(endpoint, "sysmaster"); var admin = open(endpoint, "sysadmin")) {
				execute(setup, "CREATE DATABASE slow_test WITH LOG");
				return;
			} catch (SQLException e) {
				last = e;
				Thread.sleep(2000);
			}
		}
		throw last;
	}

	private static Connection open(String endpoint, String database) throws SQLException {
		return DriverManager.getConnection(endpoint + database + ":INFORMIXSERVER=informix;DELIMIDENT=Y", "informix",
				"in4mix");
	}

	private static void query(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rs = statement.executeQuery(sql)) {
			while (rs.next()) {
				rs.getObject(1);
			}
		}
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}
}
