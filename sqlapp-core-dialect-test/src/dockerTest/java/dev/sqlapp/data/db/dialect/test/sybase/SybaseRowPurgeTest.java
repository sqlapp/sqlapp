/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sybase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import dev.sqlapp.data.db.dialect.sybase.purge.SybaseMaintenanceSessionSupport;
import dev.sqlapp.data.db.dialect.sybase.purge.SybaseRowPurgeSupport;
import dev.sqlapp.data.db.dialect.test.DriverManagerDataSource;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge through the plan and apply commands on SAP ASE 16.0 SP03 through
 * jTDS: batches limited by {@code set rowcount} on tables with all-pages and
 * data-rows locking and with round-robin partitions, filters, the refusal of
 * {@code skipLocked}, of delete triggers and of foreign keys, a restricting
 * foreign key, concurrent updates and runs in this JVM, the lock and statement
 * timeouts of a waiting batch, and the row count that a failed batch leaves on
 * the session. See {@code docs/gradle-plugin/row-purge.md}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SybaseRowPurgeTest {

	private final GenericContainer<?> ase = ReusableTestcontainers
			.configure(new GenericContainer<>(DockerImageName.parse("blieusong/ase-server:latest"))
					.withCreateContainerCmdModifier(command -> command.withHostName("ase-server")
							.withEntrypoint("/home/sybase/bin/entrypoint.sh").withWorkingDir("/home/sybase"))
					.withExposedPorts(5000).waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(4))));

	@TempDir
	Path directory;

	private DataSource dataSource;

	private int tables;

	private RowPurgeDockerScenarios db;

	@BeforeAll
	void start() throws Exception {
		ReusableTestcontainers.start(ase);
		dataSource = new DriverManagerDataSource(
				"jdbc:jtds:sybase://" + ase.getHost() + ":" + ase.getMappedPort(5000) + "/master", "sa", "sybase");
		SQLException last = null;
		for (int attempt = 0; attempt < 60; attempt++) {
			try (Connection connection = dataSource.getConnection()) {
				last = null;
				break;
			} catch (SQLException e) {
				last = e;
				Thread.sleep(2000);
			}
		}
		if (last != null) {
			throw last;
		}
	}

	@AfterAll
	void stop() {
		ReusableTestcontainers.stop(ase);
	}

	@BeforeEach
	void scenarios() {
		db = new RowPurgeDockerScenarios(dataSource, directory, false);
	}

	private static final String COLUMNS = "id BIGINT NOT NULL, created_at DATETIME NOT NULL, status VARCHAR(20) NOT NULL";

	/** A table with 25 expired rows, 20 of them closed, and 5 current rows. */
	private String table(String definition) throws SQLException {
		String table = "purge_" + Long.toUnsignedString(System.nanoTime(), 36) + "_" + ++tables;
		db.execute(definition.replace("%t", table).split(";\\s*"));
		db.insertRows("dbo." + table);
		return "dbo." + table;
	}

	/** All-pages locking, the default of ASE. */
	private String regular() throws SQLException {
		return table("CREATE TABLE %t (" + COLUMNS + ", PRIMARY KEY (id)); CREATE INDEX %t_created ON %t (created_at)");
	}

	private String dataRows() throws SQLException {
		return table("CREATE TABLE %t (" + COLUMNS + ", PRIMARY KEY (id)) LOCK DATAROWS; "
				+ "CREATE INDEX %t_created ON %t (created_at)");
	}

	@Test
	void deletesTheApprovedRowsWithSetRowcount() throws Exception {
		String table = regular();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "set rowcount @n delete from");
		assertEquals(SybaseRowPurgeSupport.STRATEGY.id(), planned.plan().target().batchStrategy());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK && !i.isError()),
				planned.issues().toString());
		assertFalse(planned.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				planned.issues().toString());
	}

	@Test
	void deletesTheApprovedRowsOfADataRowsTable() throws Exception {
		String table = dataRows();
		db.assertApprovedBatches(table, table, "set rowcount @n delete from");
	}

	@Test
	void deletesTheApprovedRowsOfAPartitionedTable() throws Exception {
		// a clustered index on a partitioned table needs the pllsort option
		String table = table("CREATE TABLE %t (" + COLUMNS + ", PRIMARY KEY NONCLUSTERED (id)) LOCK DATAROWS "
				+ "PARTITION BY ROUNDROBIN 3; CREATE INDEX %t_created ON %t (created_at) LOCAL INDEX");
		db.assertApprovedBatches(table, table, "set rowcount @n delete from");
	}

	@Test
	void deletesTheFilteredRows() throws Exception {
		String table = regular();
		db.assertFilteredDelete(table, table);
	}

	@Test
	void refusesSkipLocked() throws Exception {
		String table = regular();
		db.assertRefused(table, table, "    skipLocked: true\n", RowPurgePlanIssue.Code.UNSUPPORTED_OPTION);
	}

	/**
	 * {@code set rowcount} also limits the statements of a trigger: a table with an
	 * enabled delete trigger is refused, also when the trigger is the second one
	 * of ASE 16, which {@code sysobjects.deltrig} does not name.
	 */
	@Test
	void refusesATableWithAnEnabledDeleteTrigger() throws Exception {
		String table = regular();
		String name = table.substring("dbo.".length());
		db.execute("CREATE TABLE " + table + "_audit (id BIGINT NOT NULL)",
				"CREATE TRIGGER " + name + "_d1 ON " + table + " FOR DELETE AS INSERT " + table
						+ "_audit SELECT id FROM deleted",
				"CREATE TRIGGER " + name + "_d2 ON " + table + " FOR DELETE AS INSERT " + table
						+ "_audit SELECT id FROM deleted");
		RowPurgePolicyResult refused = db.assertRefused(table, table, "", RowPurgePlanIssue.Code.UNSUPPORTED);
		assertEquals(RowPurgePolicyResult.Status.UNSUPPORTED, refused.status());
		db.execute("ALTER TABLE " + table + " DISABLE TRIGGER " + name + "_d1");
		db.assertRefused(table, table, "", RowPurgePlanIssue.Code.UNSUPPORTED);
		db.execute("ALTER TABLE " + table + " DISABLE TRIGGER " + name + "_d2");
		RowPurgeTableResult result = db.apply(db.policies(table, ""), null);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(25, result.deletedRows());
		assertEquals(0, db.count(table + "_audit"));
	}

	@Test
	void refusesATableReferencedByAForeignKey() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id BIGINT PRIMARY KEY, parent_id BIGINT NULL REFERENCES "
				+ parent + " (id))");
		RowPurgePolicyResult result = db.assertRefused(parent, parent, "",
				RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);
		assertEquals(RowPurgePolicyResult.Status.VALIDATION_FAILED, result.status());
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id BIGINT PRIMARY KEY, parent_id BIGINT NULL REFERENCES "
				+ parent + " (id))");
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, parent + "_child");
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRow() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(this::regular, table -> table);
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRowOfADataRowsTable() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(this::dataRows, table -> table);
	}

	@Test
	void aConcurrentRunOfTheSameTableIsDeferred() throws Exception {
		String table = regular();
		db.assertConcurrentRunIsDeferred(table, table);
	}

	@Test
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		db.assertInspectionQueriesDoNotGrowPerTable("dbo",
				List.of(regular(), regular(), regular()).stream().map(t -> t.substring("dbo.".length())).toList());
	}

	@Test
	void aStatementTimeoutStopsABatchWaitingForARowLock() throws Exception {
		String table = regular();
		db.assertStatementTimeoutStopsTheBatch(table, table);
	}

	/** The lock timeout is {@code set lock wait}, in whole seconds. */
	@Test
	void aLockTimeoutStopsABatchWaitingForARowLock() throws Exception {
		String table = regular();
		File policies = db.policies(table, "");
		assertEquals(RowPurgePolicyResult.Status.CHANGES, db.plan(policies, null).status());
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try (PreparedStatement update = holder
					.prepareStatement("UPDATE " + table + " SET status = 'CLOSED' WHERE id = 1")) {
				assertEquals(1, update.executeUpdate());
			}
			long started = System.nanoTime();
			RowPurgeTableResult result = db.apply(policies, null, Duration.ofSeconds(1), Duration.ofSeconds(60), true);
			long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started);
			holder.rollback();
			assertEquals(FailureKind.LOCK_TIMEOUT, result.failureKind(),
					result.status() + " " + result.sqlState() + " " + result.message());
			assertTrue(seconds < 30, "stopped after " + seconds + " seconds");
			assertEquals(1, db.count(table + " WHERE id = 1"));
		}
	}

	/**
	 * A batch that fails waiting for a lock leaves its row count on the session;
	 * putting the session settings back sets it to {@code 0}, so the next query
	 * of the connection reads every row.
	 */
	@Test
	void puttingTheSessionBackResetsTheRowCountOfAFailedBatch() throws Exception {
		String table = regular();
		SybaseMaintenanceSessionSupport session = new SybaseMaintenanceSessionSupport();
		try (Connection holder = dataSource.getConnection(); Connection purge = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try (Statement statement = holder.createStatement()) {
				statement.executeUpdate("UPDATE " + table + " SET status = 'CLOSED' WHERE id = 1");
			}
			purge.setAutoCommit(false);
			Map<String, String> saved = session.setSessionTimeouts(purge, Duration.ofSeconds(1), null);
			try (PreparedStatement delete = purge.prepareStatement("declare @n int select @n = ? set rowcount @n "
					+ "delete from " + table + " where id >= 1 set rowcount 0")) {
				delete.setInt(1, 2);
				SQLException failure = assertThrows(SQLException.class, delete::executeUpdate);
				assertEquals(FailureKind.LOCK_TIMEOUT, new SybaseRowPurgeSupport(null).classify(failure));
			}
			purge.rollback();
			holder.rollback();
			assertEquals(2, rows(purge, table), "the failed batch left its row count");
			assertTrue(session.restoreSessionSettings(purge, saved));
			assertEquals(30, rows(purge, table));
		}
	}

	private static int rows(Connection connection, String table) throws SQLException {
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT id FROM " + table)) {
			int rows = 0;
			while (rs.next()) {
				rows++;
			}
			return rows;
		}
	}
}
