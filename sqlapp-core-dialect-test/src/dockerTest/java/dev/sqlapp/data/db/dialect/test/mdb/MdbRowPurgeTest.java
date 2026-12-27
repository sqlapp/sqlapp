/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.dialect.mdb.purge.MdbRowPurgeSupport;
import dev.sqlapp.data.db.dialect.test.DriverManagerDataSource;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;

/**
 * Row purge through the plan and apply commands on a Microsoft Access file
 * (.accdb, Access 2010 format) through UCanAccess 5.4: the batches by
 * {@code DELETE ... LIMIT ?}, the rows in the file after the run, filters, the
 * refusal of {@code skipLocked}, and restricting and cascading relationships.
 * No container is needed.
 * <p>
 * Concurrent writers are not tested: when another connection of the JVM
 * commits a change to the same file while a batch waits for its row, UCanAccess
 * 5.4.0 fails to write the change to the file, unloads the database and
 * deadlocks with the waiting batch (observed in a thread dump: the commit holds
 * the lock of {@code UcanaccessConnection} and waits for the HSQLDB session
 * that the delete trigger of UCanAccess holds while it waits for that lock).
 * The plan warns with {@code CONCURRENT_UPDATE_UNDETECTED}. UCanAccess runs no
 * data macros, so no delete trigger is tested.
 * </p>
 */
class MdbRowPurgeTest {

	@TempDir
	Path directory;

	private Path file;

	private int tables;

	private RowPurgeDockerScenarios db;

	@BeforeEach
	void scenarios() {
		file = directory.resolve("purge.accdb");
		db = new RowPurgeDockerScenarios(new DriverManagerDataSource(
				"jdbc:ucanaccess://" + file.toAbsolutePath() + ";newDatabaseVersion=V2010", null, null), directory,
				true);
	}

	/** A table with 25 expired rows, 20 of them closed, and 5 current rows. */
	private String table() throws SQLException {
		String table = "PURGE_" + ++tables;
		db.execute("CREATE TABLE " + table + " (ID LONG PRIMARY KEY, CREATED_AT DATETIME NOT NULL, "
				+ "STATUS TEXT(20) NOT NULL)", "CREATE INDEX " + table + "_CREATED ON " + table + " (CREATED_AT)");
		db.insertRows(table);
		return table;
	}

	private String child(String parent, boolean cascade) throws SQLException {
		String child = parent + "_CHILD";
		db.execute("CREATE TABLE " + child + " (ID LONG PRIMARY KEY, PARENT_ID LONG)",
				"ALTER TABLE " + child + " ADD CONSTRAINT FK_" + child + " FOREIGN KEY (PARENT_ID) REFERENCES "
						+ parent + " (ID)" + (cascade ? " ON DELETE CASCADE" : ""));
		return child;
	}

	@Test
	void deletesTheApprovedRowsInBatchesFromTheFile() throws Exception {
		String table = table();
		RowPurgePolicyResult planned = db.assertApprovedBatches(table, table, " LIMIT ?");
		assertEquals(MdbRowPurgeSupport.STRATEGY.id(), planned.plan().target().batchStrategy());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.IN_JVM_RUN_LOCK && !i.isError()),
				planned.issues().toString());
		assertTrue(planned.issues().stream()
				.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.CONCURRENT_UPDATE_UNDETECTED && !i.isError()),
				planned.issues().toString());
		assertFalse(planned.issues().stream().anyMatch(i -> i.code() == RowPurgePlanIssue.Code.MISSING_INDEX),
				planned.issues().toString());
		// a copy of the file has no SQL mirror yet: its rows are read from the file
		Path copy = Files.copy(file, directory.resolve("copy.accdb"));
		assertEquals(20, new RowPurgeDockerScenarios(
				new DriverManagerDataSource("jdbc:ucanaccess://" + copy.toAbsolutePath(), null, null), directory, true)
				.count(table));
	}

	@Test
	void deletesTheFilteredRows() throws Exception {
		String table = table();
		db.assertFilteredDelete(table, table);
	}

	@Test
	void refusesSkipLocked() throws Exception {
		String table = table();
		db.assertRefused(table, table, "    skipLocked: true\n", RowPurgePlanIssue.Code.UNSUPPORTED_OPTION);
	}

	@Test
	void refusesATableReferencedByARelationship() throws Exception {
		String parent = table();
		child(parent, false);
		RowPurgePolicyResult result = db.assertRefused(parent, parent, "",
				RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);
		assertEquals(RowPurgePolicyResult.Status.VALIDATION_FAILED, result.status());
	}

	@Test
	void aRestrictingRelationshipFailsTheBatchInEachRun() throws Exception {
		String parent = table();
		db.assertRestrictedReferenceFailsTheBatch(parent, parent, child(parent, false));
	}

	@Test
	void aCascadingRelationshipDeletesTheChildren() throws Exception {
		String parent = table();
		db.assertCascadeDeletesTheChildren(parent, parent, child(parent, true));
	}
}
