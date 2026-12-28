/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.DatabaseHealthCheck;
import dev.sqlapp.data.db.health.HealthCheckOptions;
import dev.sqlapp.data.db.health.HealthCheckResult;
import dev.sqlapp.data.db.health.HealthRuleCoverage;

/** Database health check on real SQL Server instances. */
class SqlServerHealthCheckDockerTest {

	private static final String DATABASE = "health-check db";

	private static HealthCheckResult check(final Connection connection) throws SQLException {
		return DatabaseHealthCheck.check(connection, DialectResolver.getInstance().getDialect(connection),
				HealthCheckOptions.DEFAULT);
	}

	private static List<String> findings(final HealthCheckResult result) {
		return result.findings().stream().map(finding -> finding.ruleId() + " "
				+ (finding.target().parent() == null ? "" : finding.target().parent() + ".") + finding.target().name())
				.sorted().toList();
	}

	private static Connection connect(final MSSQLServerContainer container, final String user, final String password)
			throws SQLException {
		final SQLServerDataSource dataSource = new SQLServerDataSource();
		dataSource.setURL(container.getJdbcUrl());
		dataSource.setDatabaseName(DATABASE);
		dataSource.setUser(user);
		dataSource.setPassword(password);
		dataSource.setTrustServerCertificate(true);
		return dataSource.getConnection();
	}

	@ParameterizedTest
	@ValueSource(strings = { "mcr.microsoft.com/mssql/server:2017-latest",
			"mcr.microsoft.com/mssql/server:2022-latest" })
	void checks(final String image) throws Exception {
		try (MSSQLServerContainer container = new MSSQLServerContainer(image).acceptLicense()) {
			container.start();
			try (Connection master = container.createConnection(""); Statement statement = master.createStatement()) {
				statement.execute("CREATE DATABASE [" + DATABASE + "]");
			}
			try (Connection connection = connect(container, container.getUsername(), container.getPassword());
					Statement statement = connection.createStatement()) {
				statement.execute("CREATE TABLE dbo.healthy (id int IDENTITY PRIMARY KEY, v int)");
				statement.execute("CREATE TABLE dbo.tiny (id tinyint IDENTITY(254, 1), v int)");
				statement.execute("INSERT INTO dbo.tiny (v) VALUES (1)");
				statement.execute("CREATE TABLE dbo.gone (id tinyint IDENTITY(255, 1), v int)");
				statement.execute("INSERT INTO dbo.gone (v) VALUES (1)");
				statement.execute("CREATE TABLE dbo.big (id bigint IDENTITY(9223372036854775807, 1), v int)");
				statement.execute("INSERT INTO dbo.big (v) VALUES (1)");
				// START WITH 1 leaves MINVALUE at -2^63: not half used
				statement.execute("CREATE SEQUENCE dbo.fresh AS bigint START WITH 1");
				statement.execute("CREATE SEQUENCE dbo.wide AS bigint START WITH 1700000000");
				statement.execute("CREATE TABLE dbo.narrow (id int DEFAULT (NEXT VALUE FOR dbo.wide), v int)");
				statement.execute("INSERT INTO dbo.narrow (v) VALUES (1)");
				statement.execute("CREATE SEQUENCE dbo.cycling AS int START WITH 1 MINVALUE 1 MAXVALUE 2 CYCLE");
				statement.execute("CREATE INDEX ix_v ON dbo.healthy (v)");
				statement.execute("ALTER INDEX ix_v ON dbo.healthy DISABLE");
				statement.execute("CREATE TABLE dbo.dead (id int CONSTRAINT pk_dead PRIMARY KEY)");
				statement.execute("ALTER INDEX pk_dead ON dbo.dead DISABLE");
				statement.execute("CREATE TABLE dbo.child (id int CONSTRAINT fk_ok REFERENCES dbo.healthy (id), v int)");
				statement.execute("INSERT INTO dbo.child VALUES (NULL, 1)");
				statement.execute("ALTER TABLE dbo.child WITH NOCHECK ADD CONSTRAINT ck_old CHECK (v > 5)");
				statement.execute("ALTER TABLE dbo.child ADD CONSTRAINT fk_off FOREIGN KEY (id) REFERENCES dbo.healthy (id)");
				statement.execute("ALTER TABLE dbo.child NOCHECK CONSTRAINT fk_off");
				// enabled again without a validation: the usual remainder of a bulk load
				statement.execute("ALTER TABLE dbo.child ADD CONSTRAINT fk_back FOREIGN KEY (id) REFERENCES dbo.healthy (id)");
				statement.execute("ALTER TABLE dbo.child NOCHECK CONSTRAINT fk_back");
				statement.execute("ALTER TABLE dbo.child CHECK CONSTRAINT fk_back");
				// never trusted, whatever is done
				statement.execute("ALTER TABLE dbo.child ADD CONSTRAINT fk_replication FOREIGN KEY (id) "
						+ "REFERENCES dbo.healthy (id) NOT FOR REPLICATION");

				final HealthCheckResult result = check(connection);
				assertEquals(List.of("HLT001 wide", "HLT002 big.id", "HLT002 gone.id", "HLT002 tiny.id",
						"HLT004 dead.pk_dead", "HLT004 healthy.ix_v", "HLT008 child.ck_old", "HLT008 child.fk_back",
						"HLT009 child.fk_off"), findings(result));
				assertTrue(result.indeterminate().isEmpty(), result.indeterminate().toString());
				assertTrue(result.findings().stream().filter(finding -> "pk_dead".equals(finding.target().name()))
						.allMatch(finding -> finding.reason().contains("clustered index")));
				assertEquals("dbo.narrow.id int", result.findings().stream()
						.filter(finding -> "wide".equals(finding.target().name())).findFirst().orElseThrow()
						.provenance().get("limitedBy"));

				statement.execute("CREATE LOGIN limited WITH PASSWORD = 'Str0ng-Secret-9'");
				statement.execute("CREATE USER limited FOR LOGIN limited");
				try (Connection limited = connect(container, "limited", "Str0ng-Secret-9")) {
					final HealthCheckResult hidden = check(limited);
					assertTrue(hidden.findings().isEmpty(), "the rows are missing without an error");
					assertFalse(hidden.policyPassed());
					assertEquals(5, hidden.indeterminate().size());
					assertEquals(HealthRuleCoverage.Status.INCOMPLETE, hidden.coverage().getFirst().status());
				}
				statement.execute("GRANT VIEW DEFINITION TO limited");
				try (Connection limited = connect(container, "limited", "Str0ng-Secret-9")) {
					final HealthCheckResult visible = check(limited);
					assertEquals(findings(result), findings(visible));
					assertTrue(visible.indeterminate().isEmpty());
				}

				statement.execute("UPDATE dbo.child SET v = 6");
				statement.execute("ALTER TABLE dbo.child WITH CHECK CHECK CONSTRAINT ALL");
				assertTrue(findings(check(connection)).stream().noneMatch(text -> text.contains(" child.")),
						"the action of the findings resolves them");

				// A default without a schema is resolved only when the name is unique.
				statement.execute("CREATE SEQUENCE dbo.[odd]]x] AS bigint START WITH 2000000000");
				statement.execute("CREATE TABLE dbo.unqualified (id int DEFAULT (NEXT VALUE FOR [odd]]x]), v int)");
				assertTrue(findings(check(connection)).contains("HLT002 odd]x"));
				statement.execute("CREATE SCHEMA other");
				statement.execute("CREATE SEQUENCE other.[odd]]x] AS bigint START WITH 1");
				final HealthCheckResult ambiguous = check(connection);
				assertFalse(findings(ambiguous).contains("HLT002 odd]x"));
				assertEquals(4, ambiguous.indeterminate().size(), "two sequences, two rules");
			}
		}
	}
}
