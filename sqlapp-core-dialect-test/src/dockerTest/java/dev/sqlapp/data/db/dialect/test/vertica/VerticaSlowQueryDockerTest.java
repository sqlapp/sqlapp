/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.vertica;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.StatementTextMode;

/** Slow query report from the Data Collector. Disposable container only. */
class VerticaSlowQueryDockerTest {
	private String url;

	@Test
	void reportsRequests() throws Exception {
		try (var container = new GenericContainer<>("ratiopbc/vertica-ce:v25.1.0-0").withExposedPorts(5433).waitingFor(
				Wait.forLogMessage(".*Vertica is now running.*\\n", 1).withStartupTimeout(Duration.ofMinutes(5)))) {
			container.start();
			url = "jdbc:vertica://" + container.getHost() + ":" + container.getMappedPort(5433) + "/";
			try (var connection = open("dbadmin")) {
				execute(connection, "CREATE TABLE slow_t (id INT, v VARCHAR(20))");
				for (int i = 0; i < 3; i++) {
					execute(connection, "SELECT v FROM slow_t WHERE id = " + i + " AND v = 'secret" + i + "'");
				}
				execute(connection, "SELECT COUNT(*) FROM v_internal.dc_requests_issued a "
						+ "CROSS JOIN v_internal.dc_requests_issued b CROSS JOIN v_catalog.types");
				assertThrows(SQLException.class, () -> execute(connection, "SELECT missing_c FROM slow_t"));
				SlowQueryReport report = read(connection, null, 1000);
				var lookup = find(report, "FROM slow_t WHERE").orElseThrow();
				assertEquals(3, lookup.executions());
				assertEquals(0, lookup.failedExecutions());
				assertFalse(lookup.maskedText().contains("secret"), lookup.maskedText());
				assertTrue(find(report, "CROSS JOIN").orElseThrow().totalTimeMs() > lookup.totalTimeMs());
				assertTrue(report.totalMeasuredTimeMs() >= report.statements().getFirst().totalTimeMs());
				assertTrue(report.databaseIdentity().isComplete());
				assertTrue(report.incompleteReasons().stream().anyMatch(r -> r.contains("without a digest")));
				SlowQueryReport cut = read(connection, null, 1);
				assertEquals(1, cut.statements().size());
				assertTrue(cut.truncated());
				Thread.sleep(3000);
				assertTrue(find(read(connection, Duration.ofSeconds(1), 1000), "FROM slow_t WHERE").isEmpty());
				execute(connection, "CREATE USER viewer");
			}
			try (var viewer = open("viewer")) {
				SlowQueryReport own = read(viewer, null, 1000);
				assertTrue(find(own, "FROM slow_t WHERE").isEmpty());
				assertTrue(own.incompleteReasons().stream().anyMatch(r -> r.contains("SYSMONITOR")));
			}
			try (var connection = open("dbadmin")) {
				execute(connection, "GRANT SYSMONITOR TO viewer");
				execute(connection, "ALTER USER viewer DEFAULT ROLE SYSMONITOR");
			}
			try (var viewer = open("viewer")) {
				SlowQueryReport all = read(viewer, null, 1000);
				assertEquals(3, find(all, "FROM slow_t WHERE").orElseThrow().executions());
				assertTrue(all.incompleteReasons().stream().noneMatch(r -> r.contains("SYSMONITOR")));
			}
		}
	}

	private static SlowQueryReport read(Connection connection, Duration window, int max) throws SQLException {
		return DialectResolver.getInstance().getDialect(connection).createSlowQueryReader().read(connection,
				new SlowQueryReadOptions(window, max, StatementTextMode.MASKED, Duration.ofSeconds(60)));
	}

	private static Optional<SlowQueryStatement> find(SlowQueryReport report, String text) {
		return report.statements().stream().filter(s -> s.maskedText() != null && s.maskedText().contains(text))
				.findFirst();
	}

	private Connection open(String user) throws SQLException {
		return DriverManager.getConnection(url, user, "");
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}
}
