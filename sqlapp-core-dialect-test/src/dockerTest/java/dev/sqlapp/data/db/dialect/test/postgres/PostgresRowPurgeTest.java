/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports.Binding;
import dev.sqlapp.data.db.dialect.postgres.purge.PostgresRowPurgeSupport;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge through the plan and apply commands on PostgreSQL 18: the batch by
 * {@code ctid} on regular tables and by {@code tableoid} and {@code ctid} on
 * partitioned tables and tables with inheritance children, with and without a
 * key, approval,
 * {@code SKIP LOCKED}, the checks of keys and foreign keys, concurrent updates
 * and runs, timeouts, a deferred foreign key and triggers. See
 * {@code docs/gradle-plugin/row-purge.md}.
 */
class PostgresRowPurgeTest {

	@TempDir
	Path directory;

	private static PostgreSQLContainer container;

	private static PGSimpleDataSource dataSource;

	private static int tables;

	private RowPurgeDockerScenarios db;

	@BeforeAll
	static void start() {
		container = new PostgreSQLContainer("postgres:18.4").withDatabaseName("sqlapp_row_purge")
				.withUsername("sqlapp_test").withPassword(UUID.randomUUID().toString())
				.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
						.withPortBindings(new PortBinding(Binding.bindIp("127.0.0.1"), new ExposedPort(5432))));
		container.start();
		dataSource = new PGSimpleDataSource();
		dataSource.setUrl(container.getJdbcUrl());
		dataSource.setUser(container.getUsername());
		dataSource.setPassword(container.getPassword());
	}

	@AfterAll
	static void stop() {
		if (container != null) {
			container.stop();
		}
	}

	@BeforeEach
	void scenarios() {
		db = new RowPurgeDockerScenarios(dataSource, directory, false);
	}

	/** A table with 25 expired rows, 20 of them closed, and 5 current rows. */
	private String table(String definition) throws SQLException {
		String table = "purge_" + ++tables;
		db.execute(definition.replace("%t", table));
		db.insertRows("public." + table);
		return table;
	}

	private String regular() throws SQLException {
		return table("CREATE TABLE public.%t (id bigint PRIMARY KEY, created_at timestamp NOT NULL, "
				+ "status text NOT NULL); CREATE INDEX %t_created ON public.%t (created_at)");
	}

	private String keyless() throws SQLException {
		return table("CREATE TABLE public.%t (id bigint, created_at timestamp NOT NULL, status text NOT NULL); "
				+ "CREATE INDEX %t_created ON public.%t (created_at)");
	}

	private String partitioned() throws SQLException {
		return table("CREATE TABLE public.%t (id bigint, created_at timestamp NOT NULL, status text NOT NULL, "
				+ "PRIMARY KEY (id, created_at)) PARTITION BY RANGE (created_at); "
				+ "CREATE TABLE public.%t_old PARTITION OF public.%t FOR VALUES FROM ('2019-01-01') TO ('2021-01-01'); "
				+ "CREATE TABLE public.%t_new PARTITION OF public.%t DEFAULT; "
				+ "CREATE INDEX %t_created ON public.%t (created_at)");
	}

	@Test
	void deletesTheApprovedRowsOfARegularTableInBatches() throws Exception {
		String table = regular();
		RowPurgePolicyResult planned = db.assertApprovedBatches("public." + table, "public." + table,
				"d.ctid = ANY (ARRAY(SELECT c.ctid");
		assertTrue(planned.sqlTemplate().contains("FOR UPDATE OF c"), planned.sqlTemplate());
		assertEquals(PostgresRowPurgeSupport.ROW_LOCATOR_STRATEGY.id(), planned.plan().target().batchStrategy());
	}

	@Test
	void deletesTheApprovedRowsOfATableWithoutAKeyInBatches() throws Exception {
		String table = keyless();
		RowPurgePolicyResult planned = db.assertApprovedBatches("public." + table, "public." + table,
				"d.ctid = ANY (ARRAY(SELECT c.ctid");
		assertEquals(List.of(), planned.plan().target().rowIdentityColumns());
	}

	/**
	 * The parent and its inheritance child hold the same ids at the same
	 * {@code ctid}s, so neither a key nor a {@code ctid} alone tells their rows
	 * apart: the pair with {@code tableoid} keeps each batch within
	 * {@code batchSize} and the run within {@code maxRowsPerRun}, and a second
	 * run deletes the expired rows of both tables.
	 */
	@Test
	void deletesFromATableWithInheritanceChildrenByTableAndLocation() throws Exception {
		String table = keyless();
		db.execute("CREATE TABLE public." + table + "_child () INHERITS (public." + table + ")");
		db.insertRows("public." + table + "_child");
		File policies = db.policies("public." + table, "    maxRowsPerRun: 10\n");
		File output = directory.resolve("inherited-plan.json").toFile();
		RowPurgePolicyResult planned = db.plan(policies, output);
		assertEquals(RowPurgePolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		assertEquals(50L, planned.estimate().estimatedRows());
		assertEquals(PostgresRowPurgeSupport.TABLE_ROW_LOCATOR_STRATEGY.id(), planned.plan().target().batchStrategy());
		assertTrue(planned.sqlTemplate().contains("d.tableoid::text"), planned.sqlTemplate());
		RowPurgeTableResult result = db.apply(policies, output);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(10, result.deletedRows());
		assertEquals(3, result.completedBatches());
		assertEquals(50, db.count("public." + table));
		result = db.apply(db.policies("public." + table, ""), null);
		assertEquals(40, result.deletedRows());
		assertEquals(10, db.count("public." + table));
		assertEquals(5, db.count("ONLY public." + table));
		assertEquals(5, db.count("public." + table + "_child"));
	}

	@Test
	void deletesFromAPartitionedTable() throws Exception {
		String table = partitioned();
		db.assertFilteredDelete("public." + table, "public." + table);
	}

	@Test
	void deletesTheApprovedRowsOfAPartitionedTableWithoutAKeyInBatches() throws Exception {
		String table = table("CREATE TABLE public.%t (id bigint, created_at timestamp NOT NULL, status text NOT NULL) "
				+ "PARTITION BY RANGE (created_at); "
				+ "CREATE TABLE public.%t_old PARTITION OF public.%t FOR VALUES FROM ('2019-01-01') TO ('2021-01-01'); "
				+ "CREATE TABLE public.%t_new PARTITION OF public.%t DEFAULT; "
				+ "CREATE INDEX %t_created ON public.%t (created_at)");
		RowPurgePolicyResult planned = db.assertApprovedBatches("public." + table, "public." + table,
				"d.ctid = ANY (ARRAY(SELECT l FROM b))");
		assertEquals(PostgresRowPurgeSupport.TABLE_ROW_LOCATOR_STRATEGY.id(), planned.plan().target().batchStrategy());
	}

	@Test
	void skipsLockedRows() throws Exception {
		String table = regular();
		try (Connection holder = dataSource.getConnection(); Statement statement = holder.createStatement()) {
			holder.setAutoCommit(false);
			statement.execute("SELECT id FROM public." + table + " WHERE id <= 5 FOR UPDATE");
			RowPurgeTableResult result = db.apply(db.policies("public." + table, "    skipLocked: true\n"), null);
			assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
			assertEquals(20, result.deletedRows());
			assertEquals(RowPurgeTableResult.StopReason.NO_UNLOCKED_ROWS, result.stopReason());
			holder.rollback();
		}
		assertEquals(10, db.count("public." + table));
	}

	@Test
	void skipsLockedRowsOfAPartitionedTable() throws Exception {
		String table = partitioned();
		try (Connection holder = dataSource.getConnection(); Statement statement = holder.createStatement()) {
			holder.setAutoCommit(false);
			statement.execute("SELECT id FROM public." + table + " WHERE id <= 5 FOR UPDATE");
			RowPurgeTableResult result = db.apply(db.policies("public." + table, "    skipLocked: true\n"), null);
			assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
			assertEquals(20, result.deletedRows());
			assertEquals(RowPurgeTableResult.StopReason.NO_UNLOCKED_ROWS, result.stopReason());
			holder.rollback();
		}
		assertEquals(10, db.count("public." + table));
	}

	@Test
	void refusesATableReferencedByAForeignKey() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE public." + parent + "_child (id bigint PRIMARY KEY, parent_id bigint REFERENCES public."
				+ parent + " (id))");
		RowPurgePolicyResult result = db.assertRefused("public." + parent, "public." + parent, "",
				RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);
		assertEquals(RowPurgePolicyResult.Status.VALIDATION_FAILED, result.status());
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRow() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(() -> "public." + regular(), table -> table);
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRowOfATableWithoutAKey() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(() -> "public." + keyless(), table -> table);
	}

	/**
	 * Another transaction updates the expired row {@code id = 1} so that it still
	 * matches. The batch by {@code ctid} that waited for it does not see its new
	 * version and leaves it, and a later batch deletes it: the run deletes all 25
	 * expired rows.
	 */
	@Test
	void aRowUpdatedWhileTheBatchWaitsIsDeletedByALaterBatch() throws Exception {
		String table = "public." + keyless();
		File policies = db.policies(table, "");
		try (Connection holder = dataSource.getConnection();
				PreparedStatement update = holder.prepareStatement("UPDATE " + table + " SET status = ? WHERE id = 1")) {
			holder.setAutoCommit(false);
			update.setString(1, "CLOSED");
			assertEquals(1, update.executeUpdate());
			ExecutorService executor = Executors.newSingleThreadExecutor();
			try {
				Future<RowPurgeTableResult> purge = executor
						.submit(() -> db.apply(policies, null, Duration.ofSeconds(60)));
				Thread.sleep(3000);
				assertTrue(!purge.isDone(), "the purge waits for the row lock");
				holder.commit();
				RowPurgeTableResult result = purge.get(2, TimeUnit.MINUTES);
				assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
				assertEquals(25, result.deletedRows());
				assertEquals(5, db.count(table));
			} finally {
				executor.shutdownNow();
			}
		}
	}

	/**
	 * The update of the expiry column moves the row to the default partition, and
	 * the batch waiting for its lock fails with the serialization failure
	 * {@code 40001}: a retry deletes the other rows and keeps the moved one. An
	 * update of the filter column keeps the row in its partition.
	 */
	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRowOfAPartitionedTable() throws Exception {
		String expiry = "public." + partitioned();
		boolean waited = db.assertConcurrentUpdateKeepsTheRow(expiry, expiry, "    maxRetriesPerBatch: 1\n",
				"created_at", Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).withNano(0)), 24);
		String filtered = "public." + partitioned();
		waited &= db.assertConcurrentUpdateKeepsTheRow(filtered, filtered, db.closedFilter(), "status", "OPEN", 19);
		assertTrue(waited, "the purge waited for the row lock of the other transaction");
	}

	/**
	 * Without a retry, the batch that waited for the row moved to another
	 * partition fails and is rolled back: the run fails as a deadlock and keeps
	 * the rows.
	 */
	@Test
	void aRowMovedToAnotherPartitionFailsTheBatchWithoutARetry() throws Exception {
		String table = "public." + partitioned();
		File policies = db.policies(table, "");
		try (Connection holder = dataSource.getConnection();
				PreparedStatement update = holder
						.prepareStatement("UPDATE " + table + " SET created_at = ? WHERE id = 1")) {
			holder.setAutoCommit(false);
			update.setTimestamp(1, Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).withNano(0)));
			assertEquals(1, update.executeUpdate());
			ExecutorService executor = Executors.newSingleThreadExecutor();
			try {
				Future<RowPurgeTableResult> purge = executor
						.submit(() -> db.apply(policies, null, Duration.ofSeconds(60), null, true));
				Thread.sleep(3000);
				assertTrue(!purge.isDone(), "the purge waits for the row lock");
				holder.commit();
				RowPurgeTableResult result = purge.get(2, TimeUnit.MINUTES);
				assertEquals(FailureKind.DEADLOCK, result.failureKind(),
						result.status() + " " + result.sqlState() + " " + result.message());
				assertEquals("40001", result.sqlState());
				assertEquals(30 - result.deletedRows(), db.count(table));
				assertEquals(1, db.count(table + " WHERE id = 1"));
			} finally {
				executor.shutdownNow();
			}
		}
	}

	@Test
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		db.assertInspectionQueriesDoNotGrowPerTable("public", List.of(regular(), regular(), regular()));
	}

	@Test
	void aStatementTimeoutStopsABatchWaitingForARowLock() throws Exception {
		String table = "public." + regular();
		db.assertStatementTimeoutStopsTheBatch(table, table);
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String parent = "public." + regular();
		db.execute("CREATE TABLE " + parent + "_child (id bigint PRIMARY KEY, parent_id bigint REFERENCES " + parent
				+ " (id))");
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, parent + "_child");
	}

	/**
	 * A deferred foreign key rejects the commit of the batch, not its
	 * {@code DELETE}: the commit is known to have failed, so the run is a failure
	 * of the constraint and not {@code COMMIT_UNCERTAIN}, and the next run fails
	 * the same way.
	 */
	@Test
	void aDeferredForeignKeyFailsTheCommitOfTheBatch() throws Exception {
		String parent = "public." + regular();
		db.execute("CREATE TABLE " + parent + "_child (id bigint PRIMARY KEY, parent_id bigint REFERENCES " + parent
				+ " (id) DEFERRABLE INITIALLY DEFERRED)", "INSERT INTO " + parent + "_child VALUES (1, 1)");
		File policies = db.policies(parent, "    foreignKeyPolicy: ALLOW_RESTRICT\n");
		long deleted = 0;
		for (int run = 1; run <= 2; run++) {
			RowPurgeTableResult result = db.apply(policies, null, null, null, true);
			assertEquals(FailureKind.CONSTRAINT, result.failureKind(),
					"run " + run + ": " + result.status() + " " + result.sqlState() + " " + result.message());
			assertEquals("23503", result.sqlState());
			assertTrue(Set.of(RowPurgeTableResult.Status.FAILED, RowPurgeTableResult.Status.PARTIAL_FAILED)
					.contains(result.status()), "run " + run + ": " + result.status());
			assertTrue(result.remainingRowsMayExist());
			deleted += result.deletedRows();
			assertEquals(30 - deleted, db.count(parent), "only the committed batches are deleted");
			assertEquals(1, db.count(parent + " WHERE id = 1"));
		}
		assertEquals(1, db.count(parent + "_child"));
	}

	@Test
	void aCascadingForeignKeyDeletesTheChildren() throws Exception {
		String parent = "public." + regular();
		db.execute("CREATE TABLE " + parent + "_child (id bigint PRIMARY KEY, parent_id bigint REFERENCES " + parent
				+ " (id) ON DELETE CASCADE)");
		db.assertCascadeDeletesTheChildren(parent, parent, parent + "_child");
	}

	@Test
	void aConcurrentRunOfTheSameTableIsDeferred() throws Exception {
		String table = "public." + regular();
		db.assertConcurrentRunIsDeferred(table, table);
	}

	@Test
	void theEffectsOfADeleteTriggerAreOutsideTheCounts() throws Exception {
		String table = "public." + regular();
		db.execute("CREATE TABLE " + table + "_audit (id bigint)",
				"CREATE FUNCTION " + table + "_deleted() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN INSERT INTO "
						+ table + "_audit (id) VALUES (OLD.id); RETURN OLD; END $$",
				"CREATE TRIGGER deleted AFTER DELETE ON " + table + " FOR EACH ROW EXECUTE FUNCTION " + table
						+ "_deleted()");
		db.assertTriggerEffectsAreOutsideTheCounts(table, table, table + "_audit");
	}
}
