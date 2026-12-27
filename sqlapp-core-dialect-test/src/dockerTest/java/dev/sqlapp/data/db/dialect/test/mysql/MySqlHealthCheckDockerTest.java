/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mysql.MySQLContainer;

import com.mysql.cj.jdbc.MysqlDataSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.DatabaseHealthCheck;
import dev.sqlapp.data.db.health.HealthCheckOptions;
import dev.sqlapp.data.db.health.HealthCheckResult;

/** Database health check on real MySQL servers. */
class MySqlHealthCheckDockerTest {

	private static final String COUNTER = "SELECT AUTO_INCREMENT FROM information_schema.TABLES "
			+ "WHERE TABLE_SCHEMA = 'shop-1' AND TABLE_NAME = 'stale'";

	private static HealthCheckResult check(final Connection connection, final String... schemas) throws SQLException {
		final HealthCheckOptions defaults = HealthCheckOptions.DEFAULT;
		return DatabaseHealthCheck.check(connection, DialectResolver.getInstance().getDialect(connection),
				new HealthCheckOptions(List.of(), List.of(schemas), List.of(), defaults.warnAtPercent(),
						defaults.errorAtPercent(), defaults.wraparoundWarnAtPercent(),
						defaults.wraparoundErrorAtPercent(), defaults.statementTimeout(), defaults.policy()));
	}

	private static List<String> findings(final HealthCheckResult result) {
		return result.findings().stream().map(finding -> finding.ruleId() + " " + finding.target().parent() + "."
				+ finding.target().name()).sorted().toList();
	}

	private static Connection connect(final MySQLContainer container, final String user) throws SQLException {
		final MysqlDataSource dataSource = new MysqlDataSource();
		dataSource.setURL(container.getJdbcUrl().replace("/" + container.getDatabaseName(), "/"));
		dataSource.setUser(user);
		dataSource.setPassword(container.getPassword());
		return dataSource.getConnection();
	}

	private static BigDecimal number(final Statement statement, final String sql) throws SQLException {
		try (ResultSet rs = statement.executeQuery(sql)) {
			rs.next();
			return rs.getBigDecimal(1);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "mysql:5.7", "mysql:8.0", "mysql:8.4", "mysql:9" })
	void checks(final String image) throws Exception {
		try (MySQLContainer container = new MySQLContainer(image)) {
			container.start();
			try (Connection connection = connect(container, "root"); Statement statement = connection.createStatement()) {
				final boolean current = connection.getMetaData().getDatabaseMajorVersion() >= 8;
				for (final String sql : List.of("CREATE DATABASE `shop-1`", "CREATE DATABASE other", "USE `shop-1`",
						"CREATE TABLE healthy (id int AUTO_INCREMENT PRIMARY KEY)",
						"CREATE TABLE warn (id mediumint unsigned AUTO_INCREMENT PRIMARY KEY) AUTO_INCREMENT = 13000000",
						"CREATE TABLE tiny (id tinyint AUTO_INCREMENT PRIMARY KEY)", "INSERT INTO tiny VALUES (126)",
						"CREATE TABLE big (id bigint unsigned AUTO_INCREMENT PRIMARY KEY)",
						"INSERT INTO big VALUES (18446744073709551615)",
						"CREATE TABLE half (id int unsigned AUTO_INCREMENT PRIMARY KEY) AUTO_INCREMENT = 2147483647",
						"CREATE TABLE part (id int AUTO_INCREMENT PRIMARY KEY) AUTO_INCREMENT = 2000000000 "
								+ "PARTITION BY HASH (id) PARTITIONS 2",
						"CREATE TABLE stale (id int AUTO_INCREMENT PRIMARY KEY)",
						"CREATE TABLE isam (id tinyint AUTO_INCREMENT PRIMARY KEY, v int, KEY iv (v)) ENGINE = MyISAM",
						"INSERT INTO isam VALUES (127, 1)", "ALTER TABLE isam DISABLE KEYS",
						"CREATE TABLE hidden (id int PRIMARY KEY, v int)",
						"CREATE TABLE other.tiny (id tinyint AUTO_INCREMENT PRIMARY KEY)",
						"INSERT INTO other.tiny VALUES (126)")) {
					statement.execute(sql);
				}
				final List<String> expected = new ArrayList<>(List.of("HLT001 warn.id", "HLT002 big.id",
						"HLT002 isam.id", "HLT002 part.id", "HLT002 stale.id", "HLT002 tiny.id", "HLT004 isam.iv"));
				if (current) {
					statement.execute("CREATE INDEX i_hidden ON hidden (v) INVISIBLE");
					statement.execute("ALTER TABLE hidden ADD CONSTRAINT ck_on CHECK (v > 0)");
					statement.execute("ALTER TABLE hidden ADD CONSTRAINT ck_off CHECK (v > 5) NOT ENFORCED");
					expected.add("HLT009 hidden.ck_off");
				}
				// 8.0 keeps this value for a day.
				number(statement, COUNTER);
				statement.execute("INSERT INTO stale VALUES (2000000000)");
				final BigDecimal cached = number(statement, COUNTER);

				final HealthCheckResult result = check(connection, "shop-1");
				assertEquals(expected, findings(result));
				assertTrue(result.indeterminate().isEmpty(), result.indeterminate().toString());
				assertEquals(cached, number(statement, COUNTER), "the setting of the session is restored");
				assertEquals(expected.size() + 1, check(connection).findings().size(), "and the other database");

				final HealthCheckResult exhausted = check(connection, "shop-1");
				assertTrue(exhausted.findings().stream().filter(finding -> "isam".equals(finding.target().parent())
						&& "id".equals(finding.target().name())).allMatch(finding -> finding.reason().startsWith("No value")));

				statement.execute("CREATE USER app@'%' IDENTIFIED BY '" + container.getPassword() + "'");
				statement.execute("GRANT SELECT ON `shop-1`.* TO app@'%'");
				try (Connection app = connect(container, "app")) {
					final HealthCheckResult own = check(app, "shop-1");
					assertEquals(expected, findings(own));
					assertTrue(own.indeterminate().isEmpty(), "the only checked database is visible");
					final HealthCheckResult every = check(app);
					assertEquals(expected, findings(every));
					assertEquals(4, every.indeterminate().size(), "one for each rule");
					assertFalse(check(app, "shop-1", "other").indeterminate().isEmpty());
				}
				if (current) {
					statement.execute("CREATE ROLE reader");
					statement.execute("GRANT SELECT ON *.* TO reader");
					statement.execute("GRANT reader TO app@'%'");
					statement.execute("SET DEFAULT ROLE ALL TO app@'%'");
					try (Connection app = connect(container, "app")) {
						assertTrue(check(app).indeterminate().isEmpty(), "the privilege can come from a role");
					}
				}

				statement.execute("ALTER TABLE isam ENABLE KEYS");
				statement.execute("ALTER TABLE tiny MODIFY id int AUTO_INCREMENT");
				if (current) {
					statement.execute("ALTER TABLE hidden ALTER CHECK ck_off ENFORCED");
				}
				final List<String> left = findings(check(connection, "shop-1"));
				assertEquals(List.of("HLT001 warn.id", "HLT002 big.id", "HLT002 isam.id", "HLT002 part.id",
						"HLT002 stale.id"), left, "the actions resolve the findings");

				statement.execute("CREATE TABLE grouped (g int, id int AUTO_INCREMENT, PRIMARY KEY (g, id)) "
						+ "ENGINE = MyISAM");
				final HealthCheckResult grouped = check(connection, "shop-1");
				assertEquals(left, findings(grouped));
				assertEquals(2, grouped.indeterminate().size(), "a counter for each group is not in the catalog");
			}
		}
	}
}
