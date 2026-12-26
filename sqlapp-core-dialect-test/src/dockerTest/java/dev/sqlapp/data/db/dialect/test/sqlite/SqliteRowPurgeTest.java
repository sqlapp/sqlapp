/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

import dev.sqlapp.data.db.dialect.sqlite.purge.SqliteRowPurgeSupport;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;

/**
 * Row purge through the plan and apply commands on a SQLite database file: the
 * batches by {@code rowid} and, on a {@code WITHOUT ROWID} table, by primary
 * key, filters, the refusal of {@code skipLocked}, views and foreign keys,
 * concurrent updates and runs in this JVM, triggers, and the timeouts of a
 * batch that waits for the database lock. Timestamps are stored as text, as
 * sqlapp writes them. No container is needed.
 */
class SqliteRowPurgeTest {

	@TempDir
	Path directory;

	private SQLiteDataSource dataSource;

	private int tables;

	private RowPurgeDockerScenarios db;

	@BeforeEach
	void scenarios() {
		dataSource = new SQLiteDataSource();
		dataSource.setUrl("jdbc:sqlite:" + directory.resolve("purge.sqlite"));
		dataSource.getConfig().setDateClass("TEXT");
		dataSource.getConfig().setDateStringFormat("yyyy-MM-dd HH:mm:ss");
		dataSource.setEnforceForeignKeys(true);
		db = new RowPurgeDockerScenarios(dataSource, directory, false);
	}

	/** A table with 25 expired rows, 20 of them closed, and 5 current rows. */
	private String table(String definition) throws SQLException {
		String table = "purge_" + ++tables;
		db.execute(definition.replace("%t", table).split(";\\s*"));
		db.insertRows(table);
		return table;
	}

	private String regular() throws SQLException {
		return table("CREATE TABLE %t (id INTEGER PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status VARCHAR(20) NOT NULL); CREATE INDEX %t_created ON %t (created_at)");
	}

	private String keyless() throws SQLException {
		return table("CREATE TABLE %t (id BIGINT, created_at TIMESTAMP NOT NULL, status VARCHAR(20) NOT NULL); "
				+ "CREATE INDEX %t_created ON %t (created_at)");
	}

	private String withoutRowid() throws SQLException {
		return table("CREATE TABLE %t (id BIGINT NOT NULL, created_at TIMESTAMP NOT NULL, "
				+ "status VARCHAR(20) NOT NULL, PRIMARY KEY (id)) WITHOUT ROWID; "
				+ "CREATE INDEX %t_created ON %t (created_at)");
	}

	@Test
	void deletesTheApprovedRowsInBatches() throws Exception {
		String table = regular();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "WHERE rowid IN (SELECT rowid FROM");
		assertEquals(SqliteRowPurgeSupport.ROWID_STRATEGY.id(), planned.plan().target().batchStrategy());
		assertTrue(planned.sqlTemplate().contains("< datetime(?)"), planned.sqlTemplate());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK && !i.isError()),
				planned.issues().toString());
		assertFalse(planned.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				planned.issues().toString());
	}

	@Test
	void deletesTheApprovedRowsOfATableWithoutAKey() throws Exception {
		String table = keyless();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "WHERE rowid IN (SELECT rowid FROM");
		assertEquals(List.of(), planned.plan().target().rowIdentityColumns());
	}

	@Test
	void deletesTheApprovedRowsOfATableWithoutRowid() throws Exception {
		String table = withoutRowid();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "WHERE [id] IN (SELECT [id] FROM");
		assertEquals(SqliteRowPurgeSupport.KEY_STRATEGY.id(), planned.plan().target().batchStrategy());
	}

	/**
	 * The SQLite JDBC driver writes a timestamp as epoch milliseconds by
	 * default; those rows are compared as instants.
	 */
	@Test
	void deletesTheApprovedRowsStoredAsEpochMilliseconds() throws Exception {
		SQLiteDataSource integers = new SQLiteDataSource();
		integers.setUrl("jdbc:sqlite:" + directory.resolve("purge.sqlite"));
		RowPurgeDockerScenarios millis = new RowPurgeDockerScenarios(integers, directory, false);
		String table = "purge_" + ++tables;
		millis.execute("CREATE TABLE " + table + " (id INTEGER PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status VARCHAR(20) NOT NULL)", "CREATE INDEX " + table + "_created ON " + table + " (created_at)");
		millis.insertRows(table);
		assertEquals(30, count("SELECT COUNT(*) FROM " + table + " WHERE typeof(created_at) = 'integer' "
				+ "AND created_at >= 100000000000"));
		RowPurgePolicyResult planned = millis.assertApprovedBatches(table, table, "WHERE rowid IN (SELECT rowid FROM");
		assertUsesTheIndex(planned.sqlTemplate(), table);
	}

	/** Each term of the comparison is a range that the index serves. */
	private void assertUsesTheIndex(String sql, String table) throws SQLException {
		List<String> steps = new java.util.ArrayList<>();
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
				java.sql.ResultSet rs = statement.executeQuery("EXPLAIN QUERY PLAN " + sql)) {
			while (rs.next()) {
				steps.add(rs.getString(4));
			}
		}
		assertTrue(steps.stream().noneMatch(s -> s.equals("SCAN " + table)), steps.toString());
		assertTrue(steps.stream().anyMatch(s -> s.contains("INDEX " + table + "_created")), steps.toString());
	}

	/** Unix seconds, below 10^11, and text in one column. */
	@Test
	void deletesTheExpiredRowsStoredAsUnixSecondsOrText() throws Exception {
		String table = "purge_" + ++tables;
		db.execute("CREATE TABLE " + table + " (id INTEGER PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status VARCHAR(20) NOT NULL)", "CREATE INDEX " + table + "_created ON " + table + " (created_at)",
				"INSERT INTO " + table + " VALUES (1, CAST(strftime('%s', '2020-01-01 00:00:00') AS INTEGER), 'CLOSED')",
				"INSERT INTO " + table + " VALUES (2, '2020-01-01 00:00:00', 'CLOSED')",
				"INSERT INTO " + table + " VALUES (3, CAST(strftime('%s', 'now') AS INTEGER), 'CLOSED')",
				"INSERT INTO " + table + " VALUES (4, datetime('now'), 'CLOSED')",
				"INSERT INTO " + table + " VALUES (5, julianday('2020-01-01'), 'CLOSED')");
		RowPurgeTableResult result = db.apply(db.policies(table, ""), null, null, null, false);
		assertEquals(RowPurgeTableResult.Status.APPLIED, result.status(), result.message());
		assertEquals(2, result.deletedRows());
		assertEquals(List.of(3L, 4L, 5L), ids(table));
	}

	private long count(String sql) throws SQLException {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
				java.sql.ResultSet rs = statement.executeQuery(sql)) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private List<Long> ids(String table) throws SQLException {
		List<Long> ids = new java.util.ArrayList<>();
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
				java.sql.ResultSet rs = statement.executeQuery("SELECT id FROM " + table + " ORDER BY id")) {
			while (rs.next()) {
				ids.add(rs.getLong(1));
			}
		}
		return ids;
	}

	@Test
	void deletesTheFilteredRows() throws Exception {
		String table = regular();
		db.assertFilteredDelete(table, table);
	}

	@Test
	void partialAndExpressionIndexesDoNotCount() throws Exception {
		String table = table("CREATE TABLE %t (id INTEGER PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status VARCHAR(20) NOT NULL); CREATE INDEX %t_day ON %t (date(created_at)); "
				+ "CREATE INDEX %t_open ON %t (created_at) WHERE status = 'OPEN'");
		db.assertRefused(table, table, "    requireIndex: true\n", RowPurgePlanIssue.Code.MISSING_INDEX);
	}

	@Test
	void refusesSkipLocked() throws Exception {
		String table = regular();
		db.assertRefused(table, table, "    skipLocked: true\n", RowPurgePlanIssue.Code.UNSUPPORTED_OPTION);
	}

	@Test
	void refusesAView() throws Exception {
		String table = regular();
		db.execute("CREATE VIEW " + table + "_v AS SELECT * FROM " + table);
		RowPurgePolicyResult result = db.plan(db.policies(table + "_v", ""), null);
		assertTrue(result.status().isProblem(), result.status() + " " + result.issues());
		assertEquals(30, db.count(table));
	}

	@Test
	void refusesATableReferencedByAForeignKey() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id INTEGER PRIMARY KEY, parent_id BIGINT REFERENCES " + parent
				+ " (id))");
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
		db.assertInspectionQueriesDoNotGrowPerTable("main", List.of(regular(), regular(), regular()));
	}

	/**
	 * A batch waits for the database lock that another connection holds. The
	 * shorter of the lock and statement timeouts ends the wait with
	 * {@code SQLITE_BUSY}, a lock timeout either way.
	 */
	@Test
	void theTimeoutsStopABatchWaitingForTheDatabaseLock() throws Exception {
		assertTheWaitStops(Duration.ofSeconds(60), Duration.ofSeconds(2));
		assertTheWaitStops(Duration.ofSeconds(2), Duration.ofSeconds(60));
	}

	private void assertTheWaitStops(Duration lockTimeout, Duration statementTimeout) throws Exception {
		String table = regular();
		try (Connection holder = dataSource.getConnection(); Statement statement = holder.createStatement()) {
			holder.setAutoCommit(false);
			statement.executeUpdate("UPDATE " + table + " SET status = 'CLOSED' WHERE id = 1");
			long started = System.nanoTime();
			RowPurgeTableResult result = db.apply(db.policies(table, "    maxRetriesPerBatch: 0\n"), null,
					lockTimeout, statementTimeout, true);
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
		db.execute("CREATE TABLE " + parent + "_child (id INTEGER PRIMARY KEY, parent_id BIGINT REFERENCES " + parent
				+ " (id))");
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, parent + "_child");
	}

	@Test
	void aCascadingForeignKeyDeletesTheChildren() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id INTEGER PRIMARY KEY, parent_id BIGINT REFERENCES " + parent
				+ " (id) ON DELETE CASCADE)");
		db.assertCascadeDeletesTheChildren(parent, parent, parent + "_child");
	}

	@Test
	void aConcurrentRunOfTheSameTableIsDeferred() throws Exception {
		String table = regular();
		db.assertConcurrentRunIsDeferred(table, table);
	}

	@Test
	void theEffectsOfADeleteTriggerAreOutsideTheCounts() throws Exception {
		String table = regular();
		db.execute("CREATE TABLE " + table + "_audit (id BIGINT)", "CREATE TRIGGER " + table + "_deleted AFTER DELETE ON "
				+ table + " BEGIN INSERT INTO " + table + "_audit (id) VALUES (OLD.id); END");
		db.assertTriggerEffectsAreOutsideTheCounts(table, table, table + "_audit");
	}
}
