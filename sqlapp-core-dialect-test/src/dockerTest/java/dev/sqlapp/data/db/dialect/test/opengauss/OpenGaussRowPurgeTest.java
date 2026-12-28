/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;

import dev.sqlapp.data.db.dialect.postgres.purge.PostgresRowPurgeSupport;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge through the plan and apply commands on openGauss, in a {@code PG}
 * database: the batches by {@code ctid}, and by {@code tableoid} and
 * {@code ctid} on partitioned tables and tables with inheritance children,
 * {@code skipLocked}, foreign keys, concurrent updates and runs, triggers, and
 * the lock and statement timeouts of a waiting batch. The image is
 * {@code sqlapp.test.opengauss.image}; the {@code openGauss50/60/70CompatibilityTest}
 * tasks run it on each release. See {@code docs/gradle-plugin/row-purge.md}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenGaussRowPurgeTest {

	private final OpenGaussTestDatabase opengauss = new OpenGaussTestDatabase();

	@TempDir
	Path directory;

	private PGSimpleDataSource dataSource;

	private int tables;

	private RowPurgeDockerScenarios db;

	/** The database the tests run in. */
	protected String databaseName() {
		return OpenGaussTestDatabase.PG_DATABASE;
	}

	/** The data source of {@link #databaseName()}. */
	protected javax.sql.DataSource dataSource() {
		return dataSource;
	}

	@BeforeAll
	void start() throws Exception {
		opengauss.start();
		dataSource = new PGSimpleDataSource();
		dataSource.setUrl(opengauss.url(databaseName(), ""));
		dataSource.setUser(OpenGaussTestDatabase.USER);
		dataSource.setPassword(OpenGaussTestDatabase.PASSWORD);
	}

	@AfterAll
	void stop() {
		opengauss.stop();
	}

	@BeforeEach
	void scenarios() throws Exception {
		assumeUsable();
		db = new RowPurgeDockerScenarios(dataSource, directory, false);
	}

	/** Skips the tests where {@link #databaseName()} cannot be used. */
	protected void assumeUsable() throws Exception {
	}

	/** A table with 25 expired rows, 20 of them closed, and 5 current rows. */
	private String table(String definition) throws SQLException {
		String table = "purge_" + ++tables;
		db.execute(definition.replace("%t", table).split(";\\s*"));
		db.insertRows("public." + table);
		return table;
	}

	private String regular() throws SQLException {
		return table("CREATE TABLE public.%t (id bigint PRIMARY KEY, created_at timestamp NOT NULL, "
				+ "status varchar(20) NOT NULL); CREATE INDEX %t_created ON public.%t (created_at)");
	}

	private String keyless() throws SQLException {
		return table("CREATE TABLE public.%t (id bigint, created_at timestamp NOT NULL, status varchar(20) NOT NULL); "
				+ "CREATE INDEX %t_created ON public.%t (created_at)");
	}

	/** A range partitioned table of openGauss, with a local index. */
	private String partitioned() throws SQLException {
		return table("CREATE TABLE public.%t (id bigint, created_at timestamp NOT NULL, status varchar(20) NOT NULL) "
				+ "PARTITION BY RANGE (created_at) (PARTITION p_old VALUES LESS THAN ('2021-01-01'), "
				+ "PARTITION p_new VALUES LESS THAN (MAXVALUE)); "
				+ "CREATE INDEX %t_created ON public.%t (created_at) LOCAL");
	}

	@Test
	void deletesTheApprovedRowsOfARegularTableInBatches() throws Exception {
		String table = regular();
		RowPurgePolicyResult planned = db.assertApprovedBatches("public." + table, "public." + table,
				"d.ctid = ANY (ARRAY(SELECT c.ctid");
		assertTrue(planned.sqlTemplate().contains("FOR UPDATE OF c"), planned.sqlTemplate());
		assertEquals(PostgresRowPurgeSupport.ROW_LOCATOR_STRATEGY.id(), planned.plan().target().batchStrategy());
		assertFalse(planned.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				planned.issues().toString());
	}

	@Test
	void deletesTheApprovedRowsOfATableWithoutAKeyInBatches() throws Exception {
		String table = keyless();
		RowPurgePolicyResult planned = db.assertApprovedBatches("public." + table, "public." + table,
				"d.ctid = ANY (ARRAY(SELECT c.ctid");
		assertEquals(List.of(), planned.plan().target().rowIdentityColumns());
	}

	/** The {@code tableoid} of a row of a partitioned table is its partition. */
	@Test
	void deletesTheApprovedRowsOfAPartitionedTableByPartitionAndLocation() throws Exception {
		String table = partitioned();
		RowPurgePolicyResult planned = db.assertApprovedBatches("public." + table, "public." + table,
				"d.ctid = ANY (ARRAY(SELECT l FROM b))");
		assertEquals(PostgresRowPurgeSupport.TABLE_ROW_LOCATOR_STRATEGY.id(), planned.plan().target().batchStrategy());
		assertFalse(planned.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				planned.issues().toString());
	}

	@Test
	void deletesFromAPartitionedTable() throws Exception {
		String table = partitioned();
		db.assertFilteredDelete("public." + table, "public." + table);
	}

	/** openGauss 5.0 has no table inheritance; 6.0 and 7.0 have it. */
	@Test
	void deletesFromATableWithInheritanceChildrenByTableAndLocation() throws Exception {
		String table = keyless();
		try {
			db.execute("CREATE TABLE public." + table + "_child () INHERITS (public." + table + ")");
		} catch (SQLException e) {
			// openGauss 5.0, and a MySQL-compatible (B) database, have no inheritance
			assumeFalse(String.valueOf(e.getMessage()).contains("INHERITS is not yet supported")
					|| String.valueOf(e.getMessage()).contains("inherits is not support in B-format"), e.getMessage());
			throw e;
		}
		db.insertRows("public." + table + "_child");
		RowPurgePolicyResult planned = db.plan(db.policies("public." + table, ""), null);
		assertEquals(RowPurgePolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		assertEquals(PostgresRowPurgeSupport.TABLE_ROW_LOCATOR_STRATEGY.id(), planned.plan().target().batchStrategy());
		RowPurgeTableResult result = db.apply(db.policies("public." + table, ""), null);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(50, result.deletedRows());
		assertEquals(5, db.count("ONLY public." + table));
		assertEquals(5, db.count("public." + table + "_child"));
	}

	@Test
	void skipsLockedRows() throws Exception {
		assertSkipsLockedRows(regular());
	}

	@Test
	void skipsLockedRowsOfAPartitionedTable() throws Exception {
		assertSkipsLockedRows(partitioned());
	}

	private void assertSkipsLockedRows(String table) throws Exception {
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
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		db.assertInspectionQueriesDoNotGrowPerTable("public", List.of(regular(), regular(), regular()));
	}

	@Test
	void aStatementTimeoutStopsABatchWaitingForARowLock() throws Exception {
		String table = "public." + regular();
		db.assertStatementTimeoutStopsTheBatch(table, table);
	}

	/**
	 * openGauss has no {@code lock_timeout}: the row lock wait of a batch ends
	 * after {@code update_lockwait_timeout}, which the lock timeout sets, with
	 * {@code YY003}.
	 */
	@Test
	void aLockTimeoutStopsABatchWaitingForARowLock() throws Exception {
		String table = "public." + regular();
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try (PreparedStatement update = holder
					.prepareStatement("UPDATE " + table + " SET status = 'CLOSED' WHERE id = 1")) {
				assertEquals(1, update.executeUpdate());
			}
			long started = System.nanoTime();
			RowPurgeTableResult result = db.apply(db.policies(table, ""), null, Duration.ofSeconds(1),
					Duration.ofSeconds(60), true);
			long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started);
			holder.rollback();
			assertEquals(FailureKind.LOCK_TIMEOUT, result.failureKind(),
					result.status() + " " + result.sqlState() + " " + result.message());
			assertEquals("YY003", result.sqlState());
			assertTrue(seconds < 30, "stopped after " + seconds + " seconds");
			assertEquals(1, db.count(table + " WHERE id = 1"));
		}
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String parent = "public." + regular();
		db.execute("CREATE TABLE " + parent + "_child (id bigint PRIMARY KEY, parent_id bigint REFERENCES " + parent
				+ " (id))");
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, parent + "_child");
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
				"CREATE TRIGGER deleted AFTER DELETE ON " + table + " FOR EACH ROW EXECUTE PROCEDURE " + table
						+ "_deleted()");
		db.assertTriggerEffectsAreOutsideTheCounts(table, table, table + "_audit");
	}
}
