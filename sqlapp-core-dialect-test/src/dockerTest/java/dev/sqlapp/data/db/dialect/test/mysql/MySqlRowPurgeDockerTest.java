/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mysql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.mysql.MySQLContainer;

import com.mysql.cj.jdbc.MysqlDataSource;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;

/**
 * Row purge through the plan and apply commands on MySQL 8.4:
 * {@code DELETE ... LIMIT ?} on regular and partitioned tables, the refusal of
 * statement-based binary logging and of referenced tables. See
 * {@code docs/gradle-plugin/row-purge.md}.
 */
class MySqlRowPurgeDockerTest {

	private static final MySQLContainer DB = ReusableTestcontainers.configure(new MySQLContainer("mysql:8.4"));

	private static MysqlDataSource root;

	private static int tables;

	@TempDir
	Path directory;

	private RowPurgeDockerScenarios db;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(DB);
		// root, as a session binlog_format needs SYSTEM_VARIABLES_ADMIN
		root = new MysqlDataSource();
		root.setURL(DB.getJdbcUrl());
		root.setUser("root");
		root.setPassword(DB.getPassword());
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(DB);
	}

	@BeforeEach
	void scenarios() {
		db = new RowPurgeDockerScenarios(root, directory, false);
	}

	private String table(String definition) throws SQLException {
		String table = "purge_" + ++tables;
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
		String table = regular();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, "LIMIT ?");
		assertEquals("ROW", planned.executionSettings().get("binlog_format"), planned.executionSettings().toString());
	}

	@Test
	void deletesFromAPartitionedTable() throws Exception {
		String table = table("CREATE TABLE %t (id bigint NOT NULL, created_at datetime NOT NULL, "
				+ "status varchar(10) NOT NULL, PRIMARY KEY (id, created_at), INDEX %t_created (created_at)) "
				+ "PARTITION BY RANGE COLUMNS (created_at) (PARTITION p2020 VALUES LESS THAN ('2021-01-01'), "
				+ "PARTITION pmax VALUES LESS THAN (MAXVALUE))");
		db.assertFilteredDelete(table, table);
	}

	@Test
	void refusesStatementBasedBinaryLogging() throws Exception {
		String table = regular();
		RowPurgeDockerScenarios statementLogging = new RowPurgeDockerScenarios(
				RowPurgeDockerScenarios.withSession(root, connection -> {
					try (Statement statement = connection.createStatement()) {
						statement.execute("SET SESSION binlog_format = 'STATEMENT'");
					}
				}), directory, false);
		statementLogging.assertRefused(table, table, "", RowPurgePlanIssue.Code.UNSAFE_EXECUTION_SETTING);
	}

	@Test
	void refusesAReferencedTable() throws Exception {
		String parent = regular();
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
		db.assertInspectionQueriesDoNotGrowPerTable(DB.getDatabaseName(), List.of(regular(), regular(), regular()));
	}

	@Test
	void aStatementTimeoutStopsABatchWaitingForARowLock() throws Exception {
		String table = regular();
		db.assertStatementTimeoutStopsTheBatch(table, table);
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id bigint PRIMARY KEY, parent_id bigint, "
				+ "FOREIGN KEY (parent_id) REFERENCES " + parent + " (id))");
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, parent + "_child");
	}

	@Test
	void aCascadingForeignKeyDeletesTheChildren() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_child (id bigint PRIMARY KEY, parent_id bigint, "
				+ "FOREIGN KEY (parent_id) REFERENCES " + parent + " (id) ON DELETE CASCADE)");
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
		db.execute("CREATE TABLE " + table + "_audit (id bigint)", "CREATE TRIGGER " + table + "_deleted AFTER DELETE ON "
				+ table + " FOR EACH ROW INSERT INTO " + table + "_audit (id) VALUES (OLD.id)");
		db.assertTriggerEffectsAreOutsideTheCounts(table, table, table + "_audit");
	}
}
