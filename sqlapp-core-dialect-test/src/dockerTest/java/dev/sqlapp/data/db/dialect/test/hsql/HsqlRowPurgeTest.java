/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.hsql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.dialect.hsql.purge.HsqlRowPurgeSupport;
import dev.sqlapp.data.db.dialect.test.DriverManagerDataSource;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;

/**
 * Row purge through the plan and apply commands on an in-memory HSQLDB 2.7
 * database, in its default transaction mode ({@code LOCKS}): the batches by
 * {@code DELETE ... LIMIT ?}, filters, the refusal of {@code skipLocked},
 * foreign keys, concurrent updates and runs in this JVM, and triggers. No
 * container is needed. HSQLDB has no lock wait timeout, and its JDBC query
 * timeout does not end a statement that waits for a lock, so no timeout of a
 * waiting batch is tested.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HsqlRowPurgeTest {

	@TempDir
	Path directory;

	private DriverManagerDataSource dataSource;

	private int tables;

	private RowPurgeDockerScenarios db;

	@BeforeAll
	void start() {
		dataSource = new DriverManagerDataSource("jdbc:hsqldb:mem:purge_" + UUID.randomUUID(), "SA", "");
	}

	@BeforeEach
	void scenarios() {
		db = new RowPurgeDockerScenarios(dataSource, directory, true);
	}

	/** A table with 25 expired rows, 20 of them closed, and 5 current rows. */
	private String table(String definition) throws SQLException {
		String table = "PURGE_" + ++tables;
		db.execute(definition.replace("%t", table).split(";\\s*"));
		db.insertRows("PUBLIC." + table);
		return "PUBLIC." + table;
	}

	private String regular() throws SQLException {
		return table("CREATE TABLE %t (ID BIGINT PRIMARY KEY, CREATED_AT TIMESTAMP NOT NULL, "
				+ "STATUS VARCHAR(20) NOT NULL); CREATE INDEX %t_CREATED ON %t (CREATED_AT)");
	}

	private String keyless() throws SQLException {
		return table("CREATE TABLE %t (ID BIGINT, CREATED_AT TIMESTAMP NOT NULL, STATUS VARCHAR(20) NOT NULL); "
				+ "CREATE INDEX %t_CREATED ON %t (CREATED_AT)");
	}

	@Test
	void deletesTheApprovedRowsInBatches() throws Exception {
		String table = regular();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, " LIMIT ?");
		assertEquals(HsqlRowPurgeSupport.STRATEGY.id(), planned.plan().target().batchStrategy());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK && !i.isError()),
				planned.issues().toString());
		assertFalse(planned.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				planned.issues().toString());
	}

	@Test
	void deletesTheApprovedRowsOfATableWithoutAKey() throws Exception {
		String table = keyless();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, " LIMIT ?");
		assertEquals(List.of(), planned.plan().target().rowIdentityColumns());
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
		db.execute("CREATE TABLE " + parent + "_CHILD (ID BIGINT PRIMARY KEY, PARENT_ID BIGINT REFERENCES " + parent
				+ " (ID))");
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
		db.assertInspectionQueriesDoNotGrowPerTable("PUBLIC",
				List.of(regular(), regular(), regular()).stream().map(t -> t.substring("PUBLIC.".length())).toList());
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_CHILD (ID BIGINT PRIMARY KEY, PARENT_ID BIGINT REFERENCES " + parent
				+ " (ID))");
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, parent + "_CHILD");
	}

	@Test
	void aCascadingForeignKeyDeletesTheChildren() throws Exception {
		String parent = regular();
		db.execute("CREATE TABLE " + parent + "_CHILD (ID BIGINT PRIMARY KEY, PARENT_ID BIGINT REFERENCES " + parent
				+ " (ID) ON DELETE CASCADE)");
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
				"CREATE TRIGGER " + table + "_DELETED AFTER DELETE ON " + table
						+ " REFERENCING OLD ROW AS O FOR EACH ROW INSERT INTO " + table + "_AUDIT (ID) VALUES (O.ID)");
		db.assertTriggerEffectsAreOutsideTheCounts(table, table, table + "_AUDIT");
	}
}
