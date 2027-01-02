/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sybase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.StatementTextMode;

/** Slow query report from the statement cache. Disposable container only. */
class SybaseSlowQueryDockerTest {
	@Test
	void reportsCachedStatements() throws Exception {
		try (var container = new GenericContainer<>("blieusong/ase-server:latest")
				.withCreateContainerCmdModifier(command -> command.withHostName("ase-server")
						.withEntrypoint("/home/sybase/bin/entrypoint.sh").withWorkingDir("/home/sybase"))
				.withExposedPorts(5000)
				.waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4)))) {
			container.start();
			String url = "jdbc:jtds:sybase://" + container.getHost() + ":" + container.getMappedPort(5000) + "/";
			try (var master = connect(url + "master", "sa", "sybase")) {
				execute(master, "CREATE DATABASE slow_test");
				execute(master, "EXEC sp_addlogin viewer, 'Passw0rd1'");
			}
			try (var connection = connect(url + "slow_test", "sa", "sybase")) {
				var off = assertThrows(SlowQueryException.class, () -> read(connection, 1000));
				assertTrue(off.getMessage().contains("sp_configure 'enable stmt cache monitoring', 1"), off.getMessage());
				execute(connection, "EXEC sp_configure 'enable monitoring', 1");
				execute(connection, "EXEC sp_configure 'enable stmt cache monitoring', 1");
				execute(connection, "EXEC sp_adduser viewer");
				execute(connection, "CREATE TABLE slow_t (id INT, v VARCHAR(20))");
				execute(connection, "INSERT INTO slow_t VALUES (1, 'a')");
				for (int i = 0; i < 9; i++) {
					execute(connection, "INSERT INTO slow_t SELECT id + 1, v FROM slow_t");
				}
				for (boolean automatic : new boolean[] { true, false }) {
					execute(connection, "EXEC sp_configure 'enable literal autoparam', " + (automatic ? 1 : 0));
					String alias = automatic ? "auto_a" : "plain_a";
					for (int i = 0; i < 3; i++) {
						query(connection, "SELECT v FROM slow_t " + alias + " WHERE id = " + i + " AND v <> 'secret" + i + "'");
					}
				}
				query(connection, "SELECT COUNT(*) FROM slow_t a, slow_t b, slow_t c WHERE a.id + b.id > 7 AND c.id = 1");
				query(connection, "SELECT COUNT(*) FROM master..sysobjects other_db");
				SlowQueryReport report = read(connection, 1000);
				for (String alias : new String[] { "auto_a", "plain_a" }) {
					var lookup = find(report, alias).orElseThrow();
					assertEquals(3, lookup.executions());
					assertEquals(alias.equals("auto_a") ? 1 : 3, lookup.textCount());
					assertFalse(lookup.maskedText().contains("secret"), lookup.maskedText());
					assertTrue(lookup.totalLogicalReads() > 0);
				}
				assertTrue(find(report, "_INT INT").isEmpty());
				var join = find(report, "slow_t b").orElseThrow();
				assertTrue(join.totalTimeMs() > 0);
				assertTrue(join.totalCpuTimeMs() > 0);
				assertTrue(Duration.between(join.statsSince(), report.reportedAt()).abs().toMinutes() < 5,
						join.statsSince() + " " + report.reportedAt());
				assertTrue(Duration.between(Instant.now(), report.reportedAt()).abs().toMinutes() < 5);
				assertTrue(find(report, "monCachedStatement").isEmpty());
				assertTrue(report.databaseIdentity().isComplete());
				assertTrue(read(connection, 1).truncated());
			}
			try (var viewer = connect(url + "slow_test", "viewer", "Passw0rd1")) {
				var denied = assertThrows(SlowQueryException.class, () -> read(viewer, 1000));
				assertTrue(denied.getMessage().contains("mon_role"), denied.getMessage());
			}
			try (var master = connect(url + "master", "sa", "sybase")) {
				execute(master, "GRANT ROLE mon_role TO viewer");
			}
			try (var viewer = connect(url + "slow_test", "viewer", "Passw0rd1")) {
				assertEquals(3, find(read(viewer, 1000), "auto_a").orElseThrow().executions());
			}
		}
	}

	private static SlowQueryReport read(Connection connection, int max) throws SQLException {
		return DialectResolver.getInstance().getDialect(connection).createSlowQueryReader().read(connection,
				new SlowQueryReadOptions(null, max, StatementTextMode.MASKED, Duration.ofSeconds(60)));
	}

	private static Optional<SlowQueryStatement> find(SlowQueryReport report, String text) {
		return report.statements().stream().filter(s -> s.maskedText() != null && s.maskedText().contains(text))
				.findFirst();
	}

	private static Connection connect(String url, String user, String password) throws Exception {
		for (int i = 0;; i++) {
			try {
				return DriverManager.getConnection(url, user, password);
			} catch (SQLException e) {
				if (i == 60)
					throw e;
				Thread.sleep(2000);
			}
		}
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
