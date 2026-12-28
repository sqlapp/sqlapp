/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.command.diagnostics.CheckDatabaseHealthCommand;
import dev.sqlapp.data.db.command.diagnostics.HealthCheckCommandException;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.DatabaseHealthCheck;
import dev.sqlapp.data.db.health.HealthCheckOptions;
import dev.sqlapp.data.db.health.HealthCheckResult;
import dev.sqlapp.data.diagnostics.DiagnosticFinding;
import dev.sqlapp.data.diagnostics.FailureKind;

/** Database health check on real PostgreSQL servers. */
class PostgresHealthCheckDockerTest {

	@TempDir
	Path directory;

	private static HealthCheckResult check(final Connection connection) throws SQLException {
		return DatabaseHealthCheck.check(connection, DialectResolver.getInstance().getDialect(connection),
				HealthCheckOptions.DEFAULT);
	}

	private static List<String> findings(final HealthCheckResult result) {
		return result.findings().stream().map(finding -> finding.ruleId() + " " + finding.target().name()).sorted()
				.toList();
	}

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:11.22-bullseye", "postgres:16", "postgres:18.4" })
	void checks(final String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.start();
			try (Connection connection = container.createConnection("");
					Statement statement = connection.createStatement()) {
				final int major = connection.getMetaData().getDatabaseMajorVersion();
				statement.execute("CREATE TABLE healthy (id serial PRIMARY KEY)");
				// bigint sequence on an integer column, through the default only
				statement.execute("CREATE SEQUENCE shared_seq");
				statement.execute("CREATE TABLE narrow (id integer DEFAULT nextval('shared_seq'))");
				statement.execute("SELECT setval('shared_seq', 1900000000)");
				// identity on bigint that has issued its last value
				statement.execute("CREATE TABLE full_identity (id bigint GENERATED ALWAYS AS IDENTITY)");
				statement.execute("SELECT setval('full_identity_id_seq', 9223372036854775807)");
				statement.execute("CREATE DOMAIN small_id AS smallint");
				statement.execute("CREATE SEQUENCE domain_seq");
				statement.execute("CREATE TABLE domains (id small_id DEFAULT nextval('domain_seq'))");
				statement.execute("SELECT setval('domain_seq', 25000)");
				statement.execute("CREATE SEQUENCE cycling MAXVALUE 10 CYCLE");
				statement.execute("SELECT setval('cycling', 10)");
				statement.execute("CREATE TEMP SEQUENCE ignored MAXVALUE 10");
				statement.execute("SELECT setval('ignored', 10)");
				// failed concurrent build
				statement.execute("CREATE TABLE duplicates AS SELECT 1 AS v FROM generate_series(1, 2)");
				assertThrows(SQLException.class,
						() -> statement.execute("CREATE UNIQUE INDEX CONCURRENTLY broken ON duplicates (v)"));
				if (major >= 11) {
					statement.execute("CREATE TABLE parts (v int) PARTITION BY RANGE (v)");
					statement.execute("CREATE TABLE parts_1 PARTITION OF parts FOR VALUES FROM (1) TO (9)");
					statement.execute("CREATE INDEX parts_v ON ONLY parts (v)");
				}
				constraints(statement, major);

				final HealthCheckResult result = check(connection);
				final List<String> expected = new java.util.ArrayList<>(List.of("HLT001 domain_seq",
						"HLT002 full_identity_id_seq", "HLT002 shared_seq", "HLT003 broken"));
				if (major >= 11) {
					expected.add("HLT005 parts_v");
				}
				expected.addAll(List.of("HLT008 ck_domain", "HLT008 ck_old", "HLT008 ck_parent", "HLT008 fk_old"));
				if (major >= 12) {
					expected.add("HLT008 fk_to_parts");
				}
				if (major >= 18) {
					expected.addAll(List.of("HLT008 nn_old", "HLT009 ck_documented"));
				}
				assertEquals(expected.stream().sorted().toList(), findings(result));
				statement.execute("ALTER TABLE child VALIDATE CONSTRAINT ck_old");
				statement.execute("ALTER TABLE base VALIDATE CONSTRAINT ck_parent");
				statement.execute("ALTER DOMAIN positive VALIDATE CONSTRAINT ck_domain");
				assertTrue(findings(check(connection)).stream().noneMatch(
						text -> text.endsWith("ck_old") || text.endsWith("ck_parent") || text.endsWith("ck_domain")));
				assertTrue(result.indeterminate().isEmpty(), result.indeterminate().toString());
				assertEquals(5, result.coverage().getFirst().checkedObjects());
				final DiagnosticFinding shared = result.findings().stream()
						.filter(finding -> "shared_seq".equals(finding.target().name())).findFirst().orElseThrow();
				assertEquals("public.narrow.id integer", shared.provenance().get("limitedBy"));

				lockedTableIsUndecided(container, connection);
				limitedUser(container, statement);
				runningBuild(container, connection, statement, major);
				command(container);
			}
		}
	}

	private static void constraints(final Statement statement, final int major) throws SQLException {
		statement.execute("CREATE TABLE child (id int REFERENCES healthy (id), v int CHECK (v < 100))");
		statement.execute("ALTER TABLE child ADD CONSTRAINT fk_old FOREIGN KEY (id) REFERENCES healthy (id) NOT VALID");
		statement.execute("ALTER TABLE child ADD CONSTRAINT ck_old CHECK (v > 0) NOT VALID");
		// reported once, for the parent
		statement.execute("CREATE TABLE base (v int)");
		statement.execute("CREATE TABLE derived () INHERITS (base)");
		statement.execute("ALTER TABLE base ADD CONSTRAINT ck_parent CHECK (v > 0) NOT VALID");
		statement.execute("CREATE DOMAIN positive AS int");
		statement.execute("ALTER DOMAIN positive ADD CONSTRAINT ck_domain CHECK (VALUE > 0) NOT VALID");
		if (major >= 12) {
			statement.execute("CREATE TABLE keys (id int PRIMARY KEY) PARTITION BY RANGE (id)");
			statement.execute("CREATE TABLE keys_1 PARTITION OF keys FOR VALUES FROM (1) TO (9)");
			statement.execute("CREATE TABLE to_parts (id int)");
			statement.execute("ALTER TABLE to_parts ADD CONSTRAINT fk_to_parts FOREIGN KEY (id) REFERENCES keys NOT VALID");
		}
		if (major >= 18) {
			statement.execute("ALTER TABLE child ADD CONSTRAINT nn_old NOT NULL v NOT VALID");
			statement.execute("ALTER TABLE child ADD CONSTRAINT ck_documented CHECK (v < 50) NOT ENFORCED");
		}
	}

	private static void lockedTableIsUndecided(final PostgreSQLContainer container, final Connection connection)
			throws SQLException {
		try (Connection other = container.createConnection(""); Statement statement = other.createStatement()) {
			other.setAutoCommit(false);
			statement.execute("LOCK TABLE duplicates IN SHARE UPDATE EXCLUSIVE MODE");
			final HealthCheckResult result = check(connection);
			assertFalse(findings(result).contains("HLT003 broken"));
			assertEquals(1, result.indeterminate().size());
			other.rollback();
		}
	}

	private static void limitedUser(final PostgreSQLContainer container, final Statement statement)
			throws SQLException {
		statement.execute("CREATE ROLE limited LOGIN PASSWORD 'limited'");
		statement.execute("GRANT USAGE ON SEQUENCE shared_seq TO limited");
		try (Connection limited = DriverManager.getConnection(container.getJdbcUrl(), "limited", "limited")) {
			final HealthCheckResult result = check(limited);
			assertTrue(findings(result).contains("HLT002 shared_seq"), "USAGE alone is enough");
			assertFalse(findings(result).contains("HLT002 full_identity_id_seq"));
			// four unreadable sequences, each for two rules
			assertEquals(8, result.indeterminate().size());
			assertFalse(result.policyPassed());
		}
	}

	/** A concurrent build that waits for an older transaction is not a failure. */
	private static void runningBuild(final PostgreSQLContainer container, final Connection connection,
			final Statement statement, final int major) throws Exception {
		statement.execute("CREATE TABLE busy (v int)");
		try (Connection writer = container.createConnection(""); Statement write = writer.createStatement()) {
			writer.setAutoCommit(false);
			write.execute("INSERT INTO busy VALUES (1)");
			final CompletableFuture<Void> build = CompletableFuture.runAsync(() -> {
				try (Connection builder = container.createConnection(""); Statement create = builder.createStatement()) {
					create.execute("CREATE INDEX CONCURRENTLY busy_v ON busy (v)");
				} catch (final SQLException e) {
					throw new IllegalStateException(e);
				}
			});
			final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
			boolean started = false;
			while (!started && System.nanoTime() < deadline) {
				try (var rs = statement.executeQuery("SELECT 1 FROM pg_class WHERE relname = 'busy_v'")) {
					started = rs.next();
				}
				Thread.sleep(50);
			}
			assertTrue(started);
			final HealthCheckResult result = check(connection);
			assertFalse(findings(result).contains("HLT003 busy_v"));
			assertEquals(major >= 12 ? 0 : 1, result.indeterminate().size());
			try (Connection limited = DriverManager.getConnection(container.getJdbcUrl(), "limited", "limited")) {
				final HealthCheckResult hidden = check(limited);
				assertFalse(findings(hidden).contains("HLT003 busy_v"), "progress is hidden, the lock is not");
				assertTrue(hidden.indeterminate().stream()
						.anyMatch(item -> "busy_v".equals(hidden.subjects().get(item.changeId()).name())));
			}
			writer.commit();
			build.get(30, TimeUnit.SECONDS);
		}
		assertFalse(findings(check(connection)).contains("HLT003 busy_v"));
	}

	private void command(final PostgreSQLContainer container) throws Exception {
		final PGSimpleDataSource dataSource = new PGSimpleDataSource();
		dataSource.setUrl(container.getJdbcUrl());
		dataSource.setUser(container.getUsername());
		dataSource.setPassword(container.getPassword());
		final CheckDatabaseHealthCommand command = new CheckDatabaseHealthCommand();
		command.setDataSource(dataSource);
		command.setReportFile(directory.resolve("health.json").toFile());
		command.setMarkdownReportFile(directory.resolve("health.md").toFile());
		final HealthCheckCommandException failure = assertThrows(HealthCheckCommandException.class, command::run);
		assertEquals(FailureKind.POLICY_FAILED, failure.getFailureKind());
		final String json = Files.readString(directory.resolve("health.json"));
		assertTrue(json.contains("sqlapp.database-health-report"));
		assertFalse(json.contains(container.getJdbcUrl()));
		assertTrue(Files.readString(directory.resolve("health.md")).contains("HLT003"));
	}
}
