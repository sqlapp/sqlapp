/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.duckdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import dev.sqlapp.data.db.dialect.duckdb.purge.DuckDbMaintenanceSessionSupport;
import dev.sqlapp.data.db.dialect.duckdb.purge.DuckDbRowPurgeSupport;
import dev.sqlapp.data.db.dialect.test.DriverManagerDataSource;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge through the plan and apply commands on a DuckDB database file: the
 * batches by {@code rowid}, the refusal without {@code requireIndex: false},
 * filters, the refusal of {@code skipLocked}, foreign keys, a conflicting
 * write of another transaction, the change that DuckDB does not detect, and a
 * concurrent run in this JVM. No container
 * is needed. DuckDB has no triggers, no cascading foreign keys and no lock
 * waits, so those scenarios are not tested.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DuckDbRowPurgeTest {

	private static final String NO_INDEX = "    requireIndex: false\n";

	private Path directory;

	private DriverManagerDataSource dataSource;

	private int tables;

	private RowPurgeDockerScenarios db;

	@BeforeAll
	void start() throws Exception {
		directory = Files.createTempDirectory("duckdb-purge");
		dataSource = new DriverManagerDataSource("jdbc:duckdb:" + directory.resolve("purge.duckdb"), null, null);
	}

	@BeforeEach
	void scenarios() {
		db = new RowPurgeDockerScenarios(dataSource, directory, false, NO_INDEX);
	}

	/** A table with 25 expired rows, 20 of them closed, and 5 current rows. */
	private String table(String definition) throws SQLException {
		String table = "purge_" + ++tables;
		db.execute(definition.replace("%t", table).split(";\\s*"));
		db.insertRows("main." + table);
		return "main." + table;
	}

	private String regular() throws SQLException {
		return table("CREATE TABLE main.%t (id BIGINT PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status VARCHAR(20) NOT NULL)");
	}

	private String keyless() throws SQLException {
		return table("CREATE TABLE main.%t (id BIGINT, created_at TIMESTAMP NOT NULL, status VARCHAR(20) NOT NULL)");
	}

	@Test
	void deletesTheApprovedRowsInBatches() throws Exception {
		String table = regular();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "WHERE rowid IN (SELECT rowid FROM");
		assertEquals(DuckDbRowPurgeSupport.STRATEGY.id(), planned.plan().target().batchStrategy());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK && !i.isError()),
				planned.issues().toString());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX && !i.isError()),
				planned.issues().toString());
	}

	@Test
	void deletesTheApprovedRowsOfATableWithoutAKey() throws Exception {
		String table = keyless();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "WHERE rowid IN (SELECT rowid FROM");
		assertEquals(List.of(), planned.plan().target().rowIdentityColumns());
	}

	/** An ART index serves no range, so an index does not satisfy {@code requireIndex}. */
	@Test
	void refusesAPolicyThatRequiresAnIndex() throws Exception {
		String table = regular();
		db.execute("CREATE INDEX " + table.substring("main.".length()) + "_created ON " + table + " (created_at)");
		new RowPurgeDockerScenarios(dataSource, directory, false).assertRefused(table, table, "",
				RowPurgePlanIssue.Code.MISSING_INDEX);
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

	@Test
	void refusesATableReferencedByAForeignKey() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id BIGINT PRIMARY KEY, parent_id BIGINT REFERENCES " + parent
				+ " (id))");
		RowPurgePolicyResult result = db.assertRefused(parent, parent, "",
				RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);
		assertEquals(RowPurgePolicyResult.Status.VALIDATION_FAILED, result.status());
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id BIGINT PRIMARY KEY, parent_id BIGINT REFERENCES " + parent
				+ " (id))");
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, parent + "_child");
	}

	@Test
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		db.assertInspectionQueriesDoNotGrowPerTable("main",
				List.of(regular(), regular(), regular()).stream().map(t -> t.substring("main.".length())).toList());
	}

	/**
	 * DuckDB does not wait for the row that another transaction changed in an
	 * indexed column: the batch fails as a lock timeout and keeps the row. Once
	 * that transaction commits, the next run keeps the row it took out of the
	 * match.
	 */
	@Test
	void aConflictingWriteToAnIndexedColumnFailsTheBatchAndKeepsTheRow() throws Exception {
		String table = regular();
		db.execute("CREATE INDEX " + table.substring("main.".length()) + "_created ON " + table + " (created_at)");
		File policies = db.policies(table, "");
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try (PreparedStatement update = holder
					.prepareStatement("UPDATE " + table + " SET created_at = current_timestamp WHERE id = 1")) {
				assertEquals(1, update.executeUpdate());
			}
			RowPurgeTableResult result = db.apply(policies, null, null, null, true);
			assertEquals(FailureKind.LOCK_TIMEOUT, result.failureKind(),
					result.status() + " " + result.sqlState() + " " + result.message());
			holder.commit();
		}
		RowPurgeTableResult result = db.apply(policies, null);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(1, db.count(table + " WHERE id = 1"));
		assertEquals(6, db.count(table));
	}

	/**
	 * A change to a column without an index, not yet committed, is not seen:
	 * the row is deleted and the change lost, which the plan warns of.
	 */
	@Test
	void anUncommittedChangeToAColumnWithoutAnIndexIsLost() throws Exception {
		String table = regular();
		File policies = db.policies(table, "");
		RowPurgePolicyResult planned = db.plan(policies, null);
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.CONCURRENT_UPDATE_UNDETECTED && !i.isError()),
				planned.issues().toString());
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try (PreparedStatement update = holder
					.prepareStatement("UPDATE " + table + " SET created_at = current_timestamp WHERE id = 1")) {
				assertEquals(1, update.executeUpdate());
			}
			RowPurgeTableResult result = db.apply(policies, null);
			assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
			assertEquals(25, result.deletedRows());
			holder.commit();
		}
		assertEquals(0, db.count(table + " WHERE id = 1"));
	}

	@Test
	void aConcurrentRunOfTheSameTableIsDeferred() throws Exception {
		String table = regular();
		File policies = db.policies(table, "");
		DuckDbMaintenanceSessionSupport session = new DuckDbMaintenanceSessionSupport();
		try (Connection holder = dataSource.getConnection()) {
			TableIdentity identity = session.resolveTable(holder, "main", table.substring("main.".length()));
			assertTrue(session.tryLockSession(holder, identity));
			try {
				RowPurgeTableResult second = db.apply(policies, null, null, null, true);
				assertEquals(RowPurgeTableResult.Status.DEFERRED_CONCURRENT, second.status(), second.message());
				assertEquals(30, db.count(table));
			} finally {
				session.unlockSession(holder, identity);
			}
		}
		RowPurgeTableResult result = db.apply(policies, null);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(5, db.count(table));
	}
}
