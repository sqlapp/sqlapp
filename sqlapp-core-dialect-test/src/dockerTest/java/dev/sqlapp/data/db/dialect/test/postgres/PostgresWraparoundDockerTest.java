/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.health.DatabaseHealthCheck;
import dev.sqlapp.data.db.health.HealthCheckOptions;
import dev.sqlapp.data.db.health.HealthCheckResult;
import dev.sqlapp.data.diagnostics.DiagnosticFinding;

/** Transaction ID wraparound rules of the health check on real PostgreSQL servers. */
class PostgresWraparoundDockerTest {

	/**
	 * Moves the next transaction ID (56% used) and the next multixact ID (79% used)
	 * forward while the image initializes its database.
	 */
	private static final String FORWARD = """
			#!/bin/bash
			set -e
			pg_ctl -D "$PGDATA" -m fast -w stop
			pg_resetwal -x $((1144 * 1048576)) -m $((1621 * 1048576)),1 -D "$PGDATA"
			dd if=/dev/zero of="$PGDATA/pg_xact/$(printf '%04X' 1144)" bs=8192 count=32
			dd if=/dev/zero of="$PGDATA/pg_multixact/offsets/$(printf '%04X' $((1621 * 16)))" bs=8192 count=32
			pg_ctl -D "$PGDATA" -o "-c listen_addresses=''" -w start
			""";

	private static HealthCheckResult check(final Connection connection, final String warn, final String error)
			throws SQLException {
		final HealthCheckOptions defaults = HealthCheckOptions.DEFAULT;
		return DatabaseHealthCheck.check(connection, DialectResolver.getInstance().getDialect(connection),
				new HealthCheckOptions(List.of("HLT006", "HLT007"), List.of(), List.of(), defaults.warnAtPercent(),
						defaults.errorAtPercent(), new BigDecimal(warn), new BigDecimal(error),
						defaults.statementTimeout(), defaults.policy()));
	}

	private static List<String> findings(final HealthCheckResult result) {
		return result.findings().stream().map(finding -> finding.ruleId() + " " + finding.target().name()).toList();
	}

	private static String reason(final HealthCheckResult result, final String database) {
		return result.findings().stream().filter(finding -> database.equals(finding.target().name()))
				.map(DiagnosticFinding::reason).findFirst().orElseThrow();
	}

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:14", "postgres:18.4" })
	void nearWraparound(final String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			// Without these limits autovacuum would repair the state at once.
			container.withCommand("postgres", "-c", "autovacuum_freeze_max_age=2000000000", "-c",
					"autovacuum_multixact_freeze_max_age=2000000000");
			container.withCopyToContainer(Transferable.of(FORWARD, 0755), "/docker-entrypoint-initdb.d/forward.sh");
			container.start();
			try (Connection connection = container.createConnection("");
					Statement statement = connection.createStatement()) {
				final HealthCheckResult result = check(connection, "50", "75");
				final String connected = container.getDatabaseName();
				assertEquals(List.of("HLT007 postgres", "HLT007 template0", "HLT007 template1", "HLT007 " + connected)
						.stream().sorted().toList(), findings(result).stream().sorted().toList());
				assertFalse(result.policyPassed());
				final String reason = reason(result, connected);
				assertTrue(reason.startsWith("55.85% of the transaction IDs are used; "), reason);
				assertTrue(reason.contains("79.15% of the multixact IDs are used; "), reason);
				assertTrue(reason.contains("Oldest tables: "), reason);
				assertFalse(reason.contains("Autovacuum has had to"), reason);
				assertTrue(reason(result, "template0").contains("Connect to this database"));
				assertTrue(findings(check(connection, "50", "80")).contains("HLT006 " + connected));
				assertTrue(findings(check(connection, "80", "90")).isEmpty());

				statement.execute("VACUUM");
				assertFalse(findings(check(connection, "50", "75")).contains("HLT007 " + connected),
						"the action of the finding resolves it");
			}
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:14", "postgres:18.4" })
	void namesWhatHoldsTheCleanupBack(final String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.withCommand("postgres", "-c", "autovacuum_freeze_max_age=100000", "-c",
					"max_prepared_transactions=1", "-c", "wal_level=logical", "-c", "fsync=off");
			container.start();
			try (Connection connection = container.createConnection("");
					Statement statement = connection.createStatement();
					Connection old = container.createConnection("");
					Statement oldStatement = old.createStatement()) {
				statement.execute("CREATE ROLE limited LOGIN PASSWORD 'limited'");
				statement.execute("CREATE TABLE burned (v int)");
				statement.execute("SELECT pg_create_logical_replication_slot('left_over', 'test_decoding')");
				statement.execute("BEGIN");
				statement.execute("INSERT INTO burned VALUES (0)");
				statement.execute("PREPARE TRANSACTION 'forgotten'");
				old.setAutoCommit(false);
				old.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
				oldStatement.execute("SELECT count(*) FROM burned");
				// Each block with an exception handler that writes uses one transaction ID.
				statement.execute("DO $$ BEGIN FOR i IN 1..101000 LOOP BEGIN INSERT INTO burned VALUES (i); "
						+ "EXCEPTION WHEN division_by_zero THEN NULL; END; END LOOP; END $$");

				final String database = container.getDatabaseName();
				final String reason = reason(check(connection, "0.001", "75"), database);
				assertTrue(reason.contains("Autovacuum has had to clean up since an age of 100000"), reason);
				assertTrue(reason.contains("Held back by: "), reason);
				assertTrue(reason.contains("replication slot left_over (age "), reason);
				assertTrue(reason.contains("prepared transaction forgotten (age "), reason);
				assertTrue(reason.contains("session with process ID "), reason);
				final String other = reason(check(connection, "0.001", "75"), "template0");
				assertTrue(other.contains("left_over") && !other.contains("forgotten"), other);
				try (Connection limited = DriverManager.getConnection(container.getJdbcUrl(), "limited", "limited")) {
					final HealthCheckResult seen = check(limited, "0.001", "75");
					assertTrue(seen.indeterminate().isEmpty(), "the ages need no privilege");
					final String visible = reason(seen, database);
					assertTrue(visible.contains("forgotten") && visible.contains("process ID"), visible);
				}

				old.rollback();
				statement.execute("ROLLBACK PREPARED 'forgotten'");
				statement.execute("SELECT pg_drop_replication_slot('left_over')");
				statement.execute("VACUUM (FREEZE)");
				assertFalse(findings(check(connection, "0.001", "75")).contains("HLT006 " + database));
			}
		}
	}
}
