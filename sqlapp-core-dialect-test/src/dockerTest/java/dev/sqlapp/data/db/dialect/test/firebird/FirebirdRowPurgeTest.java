/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.firebird;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.dialect.firebird.purge.FirebirdRowPurgeSupport;
import dev.sqlapp.data.db.dialect.test.DriverManagerDataSource;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge through the plan and apply commands on Firebird 5.0: the batches by
 * {@code DELETE ... ROWS ?} with and without a key, filters, the refusal of
 * {@code skipLocked}, a global temporary table and foreign keys, concurrent
 * updates and runs, triggers, and the lock and statement timeouts of a batch
 * that waits for a lock. A subclass runs it on Firebird 4.0. Firebird 3.0 is
 * not supported.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FirebirdRowPurgeTest {

	private static final String PASSWORD = "masterkey";

	@TempDir
	Path directory;

	private GenericContainer<?> firebird;

	private DriverManagerDataSource dataSource;

	private int tables;

	private RowPurgeDockerScenarios db;

	/** @return the image */
	protected String image() {
		return "jacobalberty/firebird:v5.0";
	}

	@BeforeAll
	void start() {
		firebird = ReusableTestcontainers.configure(new GenericContainer<>(DockerImageName.parse(image()))
				.withEnv("ISC_PASSWORD", PASSWORD).withEnv("FIREBIRD_DATABASE", "purge.fdb").withExposedPorts(3050)
				.waitingFor(Wait.forListeningPort()));
		ReusableTestcontainers.start(firebird);
		dataSource = new DriverManagerDataSource("jdbc:firebirdsql://" + firebird.getHost() + ":"
				+ firebird.getMappedPort(3050) + "//firebird/data/purge.fdb?encoding=UTF8", "SYSDBA", PASSWORD);
	}

	@AfterAll
	void stop() {
		ReusableTestcontainers.stop(firebird);
	}

	@BeforeEach
	void scenarios() throws SQLException {
		db = new RowPurgeDockerScenarios(dataSource, directory, true);
		if (tables == 0) {
			dropTables();
		}
	}

	/** Drops the tables of an earlier run of a reused container. */
	private void dropTables() throws SQLException {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			List<String> names = new java.util.ArrayList<>();
			try (var rs = statement.executeQuery("SELECT TRIM(RDB$RELATION_NAME) FROM RDB$RELATIONS "
					+ "WHERE RDB$RELATION_NAME STARTING WITH 'PURGE_' ORDER BY RDB$RELATION_ID DESC")) {
				while (rs.next()) {
					names.add(rs.getString(1));
				}
			}
			for (String name : names) {
				statement.execute("DROP TABLE " + name);
			}
		}
	}

	/** A table with 25 expired rows, 20 of them closed, and 5 current rows. */
	private String table(String definition) throws SQLException {
		String table = "PURGE_" + ++tables;
		db.execute(definition.replace("%t", table).split(";\\s*"));
		db.insertRows(table);
		return table;
	}

	private String regular() throws SQLException {
		return table("CREATE TABLE %t (ID BIGINT NOT NULL PRIMARY KEY, CREATED_AT TIMESTAMP NOT NULL, "
				+ "STATUS VARCHAR(20) NOT NULL); CREATE INDEX %t_CREATED ON %t (CREATED_AT)");
	}

	private String keyless() throws SQLException {
		return table("CREATE TABLE %t (ID BIGINT, CREATED_AT TIMESTAMP NOT NULL, STATUS VARCHAR(20) NOT NULL); "
				+ "CREATE DESCENDING INDEX %t_CREATED ON %t (CREATED_AT)");
	}

	@Test
	void deletesTheApprovedRowsInBatches() throws Exception {
		String table = regular();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, " ROWS ?");
		assertEquals(FirebirdRowPurgeSupport.STRATEGY.id(), planned.plan().target().batchStrategy());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK && !i.isError()),
				planned.issues().toString());
		assertFalse(planned.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				planned.issues().toString());
	}

	/** A descending index serves the range too. */
	@Test
	void deletesTheApprovedRowsOfATableWithoutAKey() throws Exception {
		String table = keyless();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, " ROWS ?");
		assertEquals(List.of(), planned.plan().target().rowIdentityColumns());
		assertFalse(planned.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				planned.issues().toString());
	}

	@Test
	void deletesTheFilteredRows() throws Exception {
		String table = regular();
		db.assertFilteredDelete(table, table);
	}

	@Test
	void anExpressionIndexDoesNotCount() throws Exception {
		String table = table("CREATE TABLE %t (ID BIGINT NOT NULL PRIMARY KEY, CREATED_AT TIMESTAMP NOT NULL, "
				+ "STATUS VARCHAR(20) NOT NULL); CREATE INDEX %t_CREATED ON %t COMPUTED BY (CAST(CREATED_AT AS DATE))");
		db.assertRefused(table, table, "    requireIndex: true\n", RowPurgePlanIssue.Code.MISSING_INDEX);
	}

	@Test
	void refusesSkipLocked() throws Exception {
		String table = regular();
		db.assertRefused(table, table, "    skipLocked: true\n", RowPurgePlanIssue.Code.UNSUPPORTED_OPTION);
	}

	@Test
	void refusesAGlobalTemporaryTable() throws Exception {
		String table = "PURGE_" + ++tables;
		db.execute("CREATE GLOBAL TEMPORARY TABLE " + table + " (ID BIGINT NOT NULL PRIMARY KEY, "
				+ "CREATED_AT TIMESTAMP NOT NULL, STATUS VARCHAR(20) NOT NULL) ON COMMIT PRESERVE ROWS",
				"CREATE INDEX " + table + "_CREATED ON " + table + " (CREATED_AT)");
		RowPurgePolicyResult result = db.plan(db.policies(table, ""), null);
		assertTrue(result.status().isProblem(), result.status() + " " + result.issues());
		assertTrue(result.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.UNSUPPORTED),
				result.issues().toString());
	}

	@Test
	void refusesATableReferencedByAForeignKey() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_CHILD (ID BIGINT NOT NULL PRIMARY KEY, PARENT_ID BIGINT REFERENCES "
				+ parent + " (ID))");
		RowPurgePolicyResult result = db.assertRefused(parent, parent, "",
				RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);
		assertEquals(RowPurgePolicyResult.Status.VALIDATION_FAILED, result.status());
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRow() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(this::regular, table -> table);
	}

	@Test
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		db.assertInspectionQueriesDoNotGrowPerTable(null, List.of(regular(), regular(), regular()));
	}

	@Test
	void aStatementTimeoutStopsABatchWaitingForALock() throws Exception {
		String table = regular();
		db.assertStatementTimeoutStopsTheBatch(table, table);
	}

	/** The lock timeout of the transaction ends the wait, which is retried and then fails. */
	@Test
	void aLockTimeoutStopsABatchWaitingForALock() throws Exception {
		String table = regular();
		try (Connection holder = dataSource.getConnection(); Statement statement = holder.createStatement()) {
			holder.setAutoCommit(false);
			statement.executeUpdate("UPDATE " + table + " SET STATUS = 'CLOSED' WHERE ID = 1");
			long started = System.nanoTime();
			RowPurgeTableResult result = db.apply(db.policies(table, "    maxRetriesPerBatch: 0\n"), null,
					Duration.ofSeconds(2), Duration.ofSeconds(60), true);
			long millis = (System.nanoTime() - started) / 1_000_000;
			holder.rollback();
			assertEquals(RowPurgeTableResult.Status.FAILED, result.status(), result.message());
			assertEquals(FailureKind.LOCK_TIMEOUT, result.failureKind(), result.message());
			assertTrue(millis < 30_000, millis + " ms");
		}
		assertEquals(30, db.count(table));
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_CHILD (ID BIGINT NOT NULL PRIMARY KEY, PARENT_ID BIGINT REFERENCES "
				+ parent + " (ID))");
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, parent + "_CHILD");
	}

	@Test
	void aCascadingForeignKeyDeletesTheChildren() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_CHILD (ID BIGINT NOT NULL PRIMARY KEY, PARENT_ID BIGINT REFERENCES "
				+ parent + " (ID) ON DELETE CASCADE)");
		db.assertCascadeDeletesTheChildren(parent, parent, parent + "_CHILD");
	}

	@Test
	void aConcurrentRunOfTheSameTableIsDeferred() throws Exception {
		String table = regular();
		db.assertConcurrentRunIsDeferred(table, table);
	}

	@Test
	void theEffectsOfADeleteTriggerAreOutsideTheCounts() throws Exception {
		String table = regular();
		db.execute("CREATE TABLE " + table + "_AUDIT (ID BIGINT)",
				"CREATE TRIGGER " + table + "_DELETED FOR " + table + " AFTER UPDATE OR DELETE AS BEGIN "
						+ "IF (DELETING) THEN INSERT INTO " + table + "_AUDIT (ID) VALUES (OLD.ID); END");
		db.assertTriggerEffectsAreOutsideTheCounts(table, table, table + "_AUDIT");
	}
}
