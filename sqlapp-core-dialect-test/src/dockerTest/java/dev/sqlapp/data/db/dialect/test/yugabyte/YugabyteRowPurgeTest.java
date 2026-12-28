/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.yugabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.dialect.yugabyte.purge.YugabyteRowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge through the plan and apply commands on YugabyteDB YSQL 15: the
 * batch by a unique key on regular and partitioned tables, approval,
 * {@code SKIP LOCKED}, the refusal of tables without a key and with
 * inheritance children, range and {@code HASH} indexes, foreign keys,
 * concurrent updates and runs, the statement timeout of a waiting batch and
 * triggers. One single-node cluster serves all cases, with default flags: row
 * purge runs no DDL. See {@code docs/gradle-plugin/row-purge.md}.
 */
class YugabyteRowPurgeTest {

	private static final String IMAGE = System.getProperty("sqlapp.test.yugabyte.image",
			"yugabytedb/yugabyte:2026.1.2.0-b137");

	@TempDir
	Path directory;

	private static GenericContainer<?> container;

	private static PGSimpleDataSource dataSource;

	private static int tables;

	private RowPurgeDockerScenarios db;

	@BeforeAll
	static void start() throws Exception {
		container = new GenericContainer<>(DockerImageName.parse(IMAGE)).withExposedPorts(5433)
				.withCommand("bin/yugabyted", "start", "--background=false");
		container.start();
		dataSource = new PGSimpleDataSource();
		dataSource.setUrl("jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(5433)
				+ "/yugabyte?connectTimeout=5&socketTimeout=120");
		dataSource.setUser("yugabyte");
		dataSource.setPassword("yugabyte");
		SQLException last = null;
		for (int attempt = 0; attempt < 90; attempt++) {
			try (Connection connection = dataSource.getConnection();
					Statement statement = connection.createStatement()) {
				statement.execute("SELECT 1");
				return;
			} catch (SQLException e) {
				last = e;
				Thread.sleep(1000);
			}
		}
		throw new IllegalStateException("YSQL did not become ready", last);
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
		db.execute(definition.replace("%t", table).split(";\\s*"));
		db.insertRows("public." + table);
		return table;
	}

	/** A range index: a single-column index of YSQL is {@code HASH} by default. */
	private String regular() throws SQLException {
		return table("CREATE TABLE public.%t (id bigint PRIMARY KEY, created_at timestamp NOT NULL, "
				+ "status text NOT NULL); CREATE INDEX %t_created ON public.%t (created_at ASC)");
	}

	private String partitioned() throws SQLException {
		return table("CREATE TABLE public.%t (id bigint, created_at timestamp NOT NULL, status text NOT NULL, "
				+ "PRIMARY KEY (id, created_at)) PARTITION BY RANGE (created_at); "
				+ "CREATE TABLE public.%t_old PARTITION OF public.%t FOR VALUES FROM ('2019-01-01') TO ('2021-01-01'); "
				+ "CREATE TABLE public.%t_new PARTITION OF public.%t DEFAULT; "
				+ "CREATE INDEX %t_created ON public.%t (created_at ASC)");
	}

	@Test
	void deletesTheApprovedRowsOfARegularTableInBatches() throws Exception {
		String table = regular();
		RowPurgePolicyResult planned = db.assertApprovedBatches("public." + table, "public." + table,
				"d.\"id\" IN (SELECT c.\"id\"");
		assertTrue(planned.sqlTemplate().contains("FOR UPDATE OF c"), planned.sqlTemplate());
		assertEquals(YugabyteRowPurgeSupport.KEY_STRATEGY.id(), planned.plan().target().batchStrategy());
		assertEquals(List.of("id"), planned.plan().target().rowIdentityColumns());
		assertFalse(planned.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				planned.issues().toString());
	}

	@Test
	void deletesTheApprovedRowsOfAPartitionedTableByItsKey() throws Exception {
		String table = partitioned();
		RowPurgePolicyResult planned = db.assertApprovedBatches("public." + table, "public." + table,
				"(d.\"id\", d.\"created_at\") IN (SELECT c.\"id\", c.\"created_at\"");
		assertEquals(YugabyteRowPurgeSupport.KEY_STRATEGY.id(), planned.plan().target().batchStrategy());
	}

	@Test
	void deletesFromAPartitionedTable() throws Exception {
		String table = partitioned();
		db.assertFilteredDelete("public." + table, "public." + table);
	}

	@Test
	void refusesATableWithoutAKey() throws Exception {
		String table = table("CREATE TABLE public.%t (id bigint, created_at timestamp NOT NULL, status text NOT NULL); "
				+ "CREATE INDEX %t_created ON public.%t (created_at ASC)");
		db.assertRefused("public." + table, "public." + table, "", RowPurgePlanIssue.Code.NO_UNIQUE_KEY);
	}

	/** Inheritance is a beta feature of YugabyteDB: such a table is refused. */
	@Test
	void refusesATableWithInheritanceChildren() throws Exception {
		String table = regular();
		db.execute("CREATE TABLE public." + table + "_child () INHERITS (public." + table + ")");
		db.assertRefused("public." + table, "public." + table, "", RowPurgePlanIssue.Code.UNSUPPORTED);
	}

	/**
	 * The default single-column index of YSQL is {@code HASH}: it cannot serve a
	 * range of the expiry column, so the plan is refused, and only warns with
	 * {@code requireIndex: false}.
	 */
	@Test
	void aHashIndexIsNotARangeIndex() throws Exception {
		String table = table("CREATE TABLE public.%t (id bigint PRIMARY KEY, created_at timestamp NOT NULL, "
				+ "status text NOT NULL); CREATE INDEX %t_created ON public.%t (created_at)");
		db.assertRefused("public." + table, "public." + table, "", RowPurgePlanIssue.Code.MISSING_INDEX);
		RowPurgePolicyResult planned = db.plan(db.policies("public." + table, "    requireIndex: false\n"), null);
		assertEquals(RowPurgePolicyResult.Status.CHANGES, planned.status(), planned.issues().toString());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX && !i.isError()),
				planned.issues().toString());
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
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		db.assertInspectionQueriesDoNotGrowPerTable("public", List.of(regular(), regular(), regular()));
	}

	/** {@code lock_timeout} does not end the wait for a row lock on YugabyteDB. */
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
