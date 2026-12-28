/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oceanbase;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;

/**
 * Row purge through the plan and apply commands on the shared disposable
 * OceanBase CE observer: batched {@code DELETE ... LIMIT ?} on regular and
 * partitioned tables, foreign-key guards, concurrent updates, lock/statement
 * timeouts, run locks and delete triggers.
 */
class OceanBaseMySqlRowPurgeTest {
	private static String database;
	private static DataSource dataSource;
	private static int tables;

	@TempDir
	Path directory;

	private RowPurgeDockerScenarios db;

	@BeforeAll
	static void start() throws SQLException {
		database = OceanBaseTestServer.createDatabase("sqlapp_obp_");
		dataSource = RowPurgeDockerScenarios.dataSource(() -> OceanBaseTestServer.connect(database,
				"connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"));
	}

	@AfterAll
	static void stop() throws SQLException {
		OceanBaseTestServer.dropDatabase(database);
	}

	@BeforeEach
	void scenarios() {
		db = new RowPurgeDockerScenarios(dataSource, directory, false);
	}

	private String table(final String definition) throws SQLException {
		final String table = "purge_" + ++tables;
		db.execute(definition.replace("%t", table));
		db.insertRows(table);
		return table;
	}

	private String regular() throws SQLException {
		return table("CREATE TABLE %t (id bigint PRIMARY KEY, created_at datetime NOT NULL, "
				+ "status varchar(10) NOT NULL, INDEX %t_created (created_at))");
	}

	@Test
	void deletesTheApprovedRowsInBatchesOfLimit() throws Exception {
		final String table = regular();
		final RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "LIMIT ?");
		assertTrue(planned.executionSettings().isEmpty(), planned.executionSettings().toString());
	}

	@Test
	void deletesFromAPartitionedTable() throws Exception {
		final String table = table("CREATE TABLE %t (id bigint NOT NULL, created_at datetime NOT NULL, "
				+ "status varchar(10) NOT NULL, PRIMARY KEY (id, created_at), INDEX %t_created (created_at)) "
				+ "PARTITION BY RANGE COLUMNS (created_at) (PARTITION p2020 VALUES LESS THAN ('2021-01-01'), "
				+ "PARTITION pmax VALUES LESS THAN (MAXVALUE))");
		db.assertFilteredDelete(table, table);
	}

	@Test
	void refusesAReferencedTable() throws Exception {
		final String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id bigint PRIMARY KEY, parent_id bigint, "
				+ "FOREIGN KEY (parent_id) REFERENCES " + parent + " (id))");
		db.assertRefused(parent, parent, "", RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRow() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(this::regular, table -> table);
	}

	@Test
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		db.assertInspectionQueriesDoNotGrowPerTable(database, List.of(regular(), regular(), regular()));
	}

	@Test
	void aStatementTimeoutStopsABatchWaitingForARowLock() throws Exception {
		final String table = regular();
		db.assertStatementTimeoutStopsTheBatch(table, table);
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		final String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id bigint PRIMARY KEY, parent_id bigint, "
				+ "FOREIGN KEY (parent_id) REFERENCES " + parent + " (id))");
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, parent + "_child");
	}

	@Test
	void aCascadingForeignKeyDeletesTheChildren() throws Exception {
		final String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id bigint PRIMARY KEY, parent_id bigint, "
				+ "FOREIGN KEY (parent_id) REFERENCES " + parent + " (id) ON DELETE CASCADE)");
		db.assertCascadeDeletesTheChildren(parent, parent, parent + "_child");
	}

	@Test
	void aConcurrentRunOfTheSameTableIsDeferred() throws Exception {
		final String table = regular();
		db.assertConcurrentRunIsDeferred(table, table);
	}

	@Test
	void theEffectsOfADeleteTriggerAreOutsideTheCounts() throws Exception {
		final String table = regular();
		db.execute("CREATE TABLE " + table + "_audit (id bigint)", "CREATE TRIGGER " + table + "_deleted AFTER DELETE ON "
				+ table + " FOR EACH ROW INSERT INTO " + table + "_audit (id) VALUES (OLD.id)");
		db.assertTriggerEffectsAreOutsideTheCounts(table, table, table + "_audit");
	}
}
