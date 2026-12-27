/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mariadb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.mariadb.MariaDBContainer;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.DatabaseHealthCheck;
import dev.sqlapp.data.db.health.HealthCheckOptions;
import dev.sqlapp.data.db.health.HealthCheckResult;

/** Database health check on real MariaDB servers. */
class MariadbHealthCheckDockerTest {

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

	private static List<String> undecided(final HealthCheckResult result) {
		return result.indeterminate().stream().map(evaluation -> evaluation.ruleId()).sorted().toList();
	}

	private static Connection connect(final MariaDBContainer container, final String user) throws SQLException {
		final MariaDbDataSource dataSource = new MariaDbDataSource();
		dataSource.setUrl(container.getJdbcUrl().replace("/" + container.getDatabaseName(), "/"));
		dataSource.setUser(user);
		dataSource.setPassword(container.getPassword());
		return dataSource.getConnection();
	}

	private static void execute(final Statement statement, final String... sqls) throws SQLException {
		for (final String sql : sqls) {
			statement.execute(sql);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mariadb:10.5", "mariadb:11.4", "mariadb:11.8" })
	void checks(final String image) throws Exception {
		try (MariaDBContainer container = new MariaDBContainer(image).withUrlParam("sslMode", "disable")) {
			container.start();
			try (Connection connection = connect(container, "root"); Statement statement = connection.createStatement()) {
				execute(statement, "CREATE DATABASE `shop-1`", "CREATE DATABASE other", "USE `shop-1`",
						"CREATE TABLE healthy (id int AUTO_INCREMENT PRIMARY KEY)",
						"CREATE TABLE tiny (id tinyint AUTO_INCREMENT PRIMARY KEY)", "INSERT INTO tiny VALUES (127)",
						"CREATE TABLE versioned (id tinyint AUTO_INCREMENT PRIMARY KEY, v int) WITH SYSTEM VERSIONING",
						"INSERT INTO versioned VALUES (126, 1)",
						"CREATE TABLE aria (id int PRIMARY KEY, v int, KEY iv (v)) ENGINE = Aria",
						"INSERT INTO aria VALUES (1, 1)", "ALTER TABLE aria DISABLE KEYS",
						"CREATE SEQUENCE s_healthy", "CREATE SEQUENCE s_zero INCREMENT 0",
						"CREATE SEQUENCE s_warn START 80 MAXVALUE 100 NOCACHE",
						"CREATE SEQUENCE `s-gone` START 2 MAXVALUE 2 NOCACHE", "SELECT NEXTVAL(`s-gone`)",
						"CREATE SEQUENCE s_down INCREMENT -1 START -95 MINVALUE -100 NOCACHE",
						"CREATE SEQUENCE s_cycle START 99 MAXVALUE 100 NOCACHE CYCLE",
						"CREATE SEQUENCE s_narrow START 30000 NOCACHE",
						"CREATE TABLE filled (a smallint DEFAULT NEXTVAL(s_narrow), b int DEFAULT NEXTVAL(s_healthy))");
				final List<String> expected = List.of("HLT001 s_warn", "HLT002 s-gone", "HLT002 s_down",
						"HLT002 s_narrow", "HLT002 tiny.id", "HLT002 versioned.id", "HLT004 aria.iv");
				final HealthCheckResult result = check(connection);
				assertEquals(expected, findings(result));
				assertTrue(result.indeterminate().isEmpty(), result.indeterminate().toString());
				assertEquals("shop-1.filled.a smallint", result.findings().stream()
						.filter(finding -> "s_narrow".equals(finding.target().name())).findFirst().orElseThrow()
						.provenance().get("limitedBy"));
				assertTrue(result.findings().stream().filter(finding -> "tiny".equals(finding.target().parent()))
						.allMatch(finding -> finding.reason().startsWith("No value is left")));

				final String password = "'" + container.getPassword() + "'";
				execute(statement, "CREATE USER app@'%' IDENTIFIED BY " + password,
						"GRANT SELECT ON `shop-1`.* TO app@'%'", "CREATE USER part@'%' IDENTIFIED BY " + password,
						"GRANT INSERT ON `shop-1`.* TO part@'%'", "GRANT SELECT ON `shop-1`.s_warn TO part@'%'",
						"GRANT SELECT ON `shop-1`.s_down TO part@'%'", "CREATE ROLE reader",
						"GRANT SELECT ON *.* TO reader", "CREATE USER member@'%' IDENTIFIED BY " + password,
						"GRANT reader TO member@'%'", "SET DEFAULT ROLE reader FOR member@'%'");
				try (Connection app = connect(container, "app")) {
					if (image.endsWith(":10.5")) {
						// This version hides a table when INSERT on the sequence of a default is missing.
						final List<String> visible = expected.stream().filter(finding -> !finding.contains("s_narrow"))
								.toList();
						// The indexes are also hidden, but only until somebody else opens the table.
						statement.execute("FLUSH TABLES");
						final HealthCheckResult closed = check(app, "shop-1");
						assertEquals(visible, findings(closed));
						assertEquals(List.of("HLT001", "HLT002", "HLT004"), undecided(closed));
						statement.executeQuery("SELECT * FROM filled").close();
						final HealthCheckResult open = check(app, "shop-1");
						assertEquals(visible, findings(open));
						assertEquals(List.of("HLT001", "HLT002"), undecided(open));
						execute(statement, "GRANT INSERT ON `shop-1`.s_narrow TO app@'%'",
								"GRANT INSERT ON `shop-1`.s_healthy TO app@'%'");
					}
				}
				try (Connection app = connect(container, "app")) {
					final HealthCheckResult own = check(app, "shop-1");
					assertEquals(expected, findings(own));
					assertTrue(own.indeterminate().isEmpty());
					assertEquals(3, check(app).indeterminate().size(), "one for each rule");
				}
				try (Connection member = connect(container, "member")) {
					assertEquals(image.endsWith(":10.5") ? List.of("HLT001", "HLT002") : List.of(), undecided(check(member)),
							"the privilege can come from a role");
				}
				try (Connection part = connect(container, "part")) {
					final HealthCheckResult some = check(part, "shop-1");
					assertTrue(findings(some).containsAll(List.of("HLT001 s_warn", "HLT002 s_down")),
							"readable sequences are checked: " + findings(some));
					// 10.5 also hides the table, whose sequences need SELECT as well.
					assertEquals(3 + 2 * (image.endsWith(":10.5") ? 6 : 5), some.indeterminate().size(),
							"each rule, and five sequences for two rules: " + some.indeterminate());
				}

				execute(statement, "ALTER TABLE aria ENABLE KEYS", "ALTER SEQUENCE s_warn MAXVALUE 1000",
						"ALTER SEQUENCE `s-gone` MAXVALUE 1000", "ALTER TABLE tiny MODIFY id int AUTO_INCREMENT",
						"ALTER TABLE filled MODIFY a int DEFAULT NEXTVAL(s_narrow)");
				assertEquals(List.of("HLT002 s_down", "HLT002 versioned.id"), findings(check(connection)),
						"the actions resolve the findings");
			}
		}
	}
}
