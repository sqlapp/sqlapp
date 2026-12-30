/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.DatabaseHealthCheck;
import dev.sqlapp.data.db.health.HealthCheckOptions;
import dev.sqlapp.data.db.health.HealthCheckResult;

/** Database health check on real TiDB containers. */
class TiDbHealthCheckDockerTest {
	private static String database;

	@BeforeAll
	static void setUp() throws Exception {
		database = TiDbTestServer.createDatabase("ti_health_");
	}

	@AfterAll
	static void tearDown() throws Exception {
		TiDbTestServer.dropDatabase(database);
	}

	private static HealthCheckResult check(final Connection connection, final String... schemas) throws SQLException {
		final HealthCheckOptions defaults = HealthCheckOptions.DEFAULT;
		return DatabaseHealthCheck.check(connection, DialectResolver.getInstance().getDialect(connection),
				new HealthCheckOptions(List.of(), List.of(schemas), List.of(), defaults.warnAtPercent(),
						defaults.errorAtPercent(), defaults.wraparoundWarnAtPercent(),
						defaults.wraparoundErrorAtPercent(), defaults.statementTimeout(), defaults.policy()));
	}

	private static List<String> findings(final HealthCheckResult result) {
		return result.findings().stream().map(finding -> finding.ruleId() + " "
				+ (finding.target().parent() == null ? "" : finding.target().parent() + ".") + finding.target().name())
				.sorted().toList();
	}

	@Test
	void checksAutoIncrementAndReportsUnreadSequencesAndPrivileges() throws Exception {
		final String appUser = "hlth_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
		final String password = "hlth-pass-123";
		try (Connection connection = TiDbTestServer.connect(database, null);
				Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE healthy (id INT AUTO_INCREMENT PRIMARY KEY)");
			statement.execute("CREATE TABLE warn_tbl (id TINYINT AUTO_INCREMENT PRIMARY KEY)");
			statement.execute("INSERT INTO warn_tbl VALUES (100)");
			statement.execute("CREATE TABLE err_tbl (id TINYINT AUTO_INCREMENT PRIMARY KEY)");
			statement.execute("INSERT INTO err_tbl VALUES (127)");

			final HealthCheckResult initial = check(connection, database);
			assertEquals(List.of("HLT001 warn_tbl.id", "HLT002 err_tbl.id"), findings(initial));
			assertTrue(initial.indeterminate().isEmpty(), initial.indeterminate().toString());

			// A TiDB sequence has no readable position in information_schema.SEQUENCES and must be indeterminate.
			statement.execute("CREATE SEQUENCE seq_unread START WITH 10 MAXVALUE 100");
			final HealthCheckResult withSeq = check(connection, database);
			assertEquals(List.of("HLT001 warn_tbl.id", "HLT002 err_tbl.id"), findings(withSeq));
			assertFalse(withSeq.indeterminate().isEmpty(), "Sequence position cannot be read and must be indeterminate");
			statement.execute("DROP SEQUENCE seq_unread");

			try {
				statement.execute("CREATE USER '" + appUser + "'@'%' IDENTIFIED BY '" + password + "'");
				statement.execute("GRANT SELECT ON `" + database + "`.* TO '" + appUser + "'@'%'");
				try (Connection limited = DriverManager.getConnection(
						TiDbTestServer.url("", "allowPublicKeyRetrieval=true"), appUser, password)) {
					final HealthCheckResult scoped = check(limited, database);
					assertEquals(List.of("HLT001 warn_tbl.id", "HLT002 err_tbl.id"), findings(scoped));
					assertTrue(scoped.indeterminate().isEmpty(), scoped.indeterminate().toString());

					final HealthCheckResult allSchemas = check(limited);
					assertEquals(2, allSchemas.indeterminate().size(), "HLT001 and HLT002 must note hidden schemas");
				}
			} finally {
				statement.execute("DROP USER IF EXISTS '" + appUser + "'@'%'");
			}
		}
	}
}
