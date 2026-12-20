/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.sqlapp.jdbc.client.WriteEntities.Employee;

/** The import through a staging table, with commits while it is loaded. */
class FileImportStagingTest extends AbstractFileImportTest {

	private final StagingH2 dialect = new StagingH2();

	@Override
	TestDatabase open() throws Exception {
		return TestDatabase.h2();
	}

	@Override
	SqlappJdbcClient.Builder builder() {
		return super.builder().dialect(dialect);
	}

	@Override
	ImportRoute upsertRoute() {
		return ImportRoute.STAGING;
	}

	private FileImport threeRows() {
		return employees("code,name\nA,a\nB,b\nC,c\n").matchKey("code");
	}

	private boolean stagingExists() {
		return jdbc.sql("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = 'import_staging'")
				.query(Long.class).single() == 1;
	}

	private long commits() {
		return database.events.stream().filter("commit"::equals).count();
	}

	private void createStaging() throws Exception {
		database.execute("CREATE TABLE \"import_staging\" (\"code\" VARCHAR(10), \"name\" VARCHAR(30))");
	}

	@Test
	void loadIsCommittedInParts() throws Exception {
		final ImportResult result = threeRows().stagingCommitRows(2).merge();
		assertEquals(2, result.getStagingCommits());
		assertFalse(result.isDirectLoad());
		assertTrue(result.isKeyCollationChecked());
		assertFalse(result.isStagingTableRemaining());
		assertFalse(stagingExists());
		assertEquals("A|a|null|n/a\nB|b|null|n/a\nC|c|null|n/a", employees());
		// Exactly the rows of the setting: three rows in parts of three are one commit.
		assertEquals(1, threeRows().stagingCommitRows(3).merge().getStagingCommits());
	}

	@Test
	void directLoadIsNotSplit() throws Exception {
		dialect.direct = true;
		final ImportResult result = threeRows().stagingCommitRows(1).merge();
		assertTrue(result.isDirectLoad());
		assertEquals(0, result.getStagingCommits());
	}

	@Test
	void joinedTransactionIsNotCommitted() throws Exception {
		database.events.clear();
		jdbc.inTransaction(tx -> {
			assertEquals(TransactionOutcome.PENDING, tx.importFile(file("a.csv", "code\nA\n")).into(Employee.class)
					.matchKey("code").merge().getTransactionOutcome());
			assertEquals(0, commits());
			return null;
		});
		assertEquals(1, commits());
	}

	/** DDL of H2 commits, so the default route cannot join here. */
	@Override
	@Test
	void joinsTheSurroundingTransaction() throws Exception {
		dialect.joins = false;
		super.joinsTheSurroundingTransaction();
	}

	@Test
	void existingTableRollsBackWithTheSurroundingTransaction() throws Exception {
		createStaging();
		assertThrows(IllegalStateException.class, () -> jdbc.inTransaction(tx -> {
			tx.importFile(file("a.csv", "code,name\nA,a\n")).into(Employee.class).matchKey("code")
					.stagingTable("import_staging").merge();
			throw new IllegalStateException("roll back");
		}));
		assertEquals("", employees());
	}

	@Test
	void aFailureAfterCommittedPartsLeavesTheTargetUnchanged() throws Exception {
		dialect.beforeApply = () -> {
			throw new IllegalStateException("stop");
		};
		final ImportException e = assertThrows(ImportException.class, () -> threeRows().stagingCommitRows(1).merge());
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		assertFalse(e.getResult().isStagingTableRemaining());
		assertFalse(stagingExists());
		assertEquals("", employees());
	}

	@Test
	void keysEqualForTheDatabaseAreRefused() throws Exception {
		database.execute("CREATE TABLE \"import_staging\" (\"code\" VARCHAR_IGNORECASE(10))");
		final ImportException e = assertThrows(ImportException.class,
				() -> employees("code\nA\na\n").matchKey("code").stagingTable("import_staging").merge());
		assertEquals(ImportException.Reason.DUPLICATE_KEY, e.getReason());
		assertEquals(TransactionOutcome.NOT_REQUIRED, e.getResult().getTransactionOutcome());
		assertEquals("", employees());
		// The committed rows of the split load are removed again.
		assertEquals(0L, jdbc.sql("SELECT COUNT(*) FROM \"import_staging\"").query(Long.class).single());
	}

	@Test
	void existingTableIsEmptiedAndKept() throws Exception {
		createStaging();
		final ImportResult result = threeRows().stagingTable("import_staging").merge();
		assertEquals(ImportRoute.STAGING, result.getRoute());
		assertTrue(stagingExists());
		assertEquals(0L, jdbc.sql("SELECT COUNT(*) FROM \"import_staging\"").query(Long.class).single());
		database.execute("INSERT INTO \"import_staging\" VALUES('X', 'x')");
		final ImportException e = assertThrows(ImportException.class,
				() -> employees("code,name\nD,d\n").matchKey("code").stagingTable("import_staging").merge());
		assertTrue(e.getMessage().contains("not empty"), e.getMessage());
		// Rows of somebody else are neither applied nor deleted.
		assertEquals(1L, jdbc.sql("SELECT COUNT(*) FROM \"import_staging\"").query(Long.class).single());
		assertEquals("A|a|null|n/a\nB|b|null|n/a\nC|c|null|n/a", employees());
	}

	@Test
	void theTargetIsNotAStagingTable() throws Exception {
		for (final String name : List.of("employee", "PUBLIC.employee")) {
			final ImportException e = assertThrows(ImportException.class, () -> threeRows().stagingTable(name).merge());
			assertTrue(e.getMessage().contains("is the target"), e.getMessage());
			assertEquals(TransactionOutcome.NOT_REQUIRED, e.getResult().getTransactionOutcome());
			assertFalse(e.getResult().isStagingTableRemaining());
		}
		assertEquals("", employees());
	}

	@Test
	void aProductThatCommitsForStagingNeedsItsOwnConnection() throws Exception {
		dialect.joins = false;
		assertEquals(ImportRoute.JDBC_BATCH, threeRows().merge().getRoute());
		assertEquals(ImportRoute.STAGING, threeRows().staging(StagingMode.REQUIRED).merge().getRoute());
		assertThrows(ImportException.class, () -> jdbc.inTransaction(tx -> tx.importFile(file("a.csv", "code\nA\n"))
				.into(Employee.class).matchKey("code").staging(StagingMode.REQUIRED).merge()));
		createStaging();
		assertEquals(ImportRoute.STAGING,
				jdbc.inTransaction(tx -> tx.importFile(file("a.csv", "code,name\nA,x\n")).into(Employee.class)
						.matchKey("code").stagingTable("import_staging").merge()).getRoute());
		assertEquals("x", employee("A").getName());
	}

	@Test
	void noneCreatesNoTable() throws Exception {
		final ImportResult result = threeRows().staging(StagingMode.NONE).merge();
		assertEquals(ImportRoute.JDBC_BATCH, result.getRoute());
		assertEquals(null, result.getStagingTable());
		assertFalse(result.isKeyCollationChecked());
		assertThrows(ImportException.class,
				() -> threeRows().staging(StagingMode.NONE).stagingCommitRows(1).merge());
	}

	@Test
	void aFailingFinalCommitRunsNoMoreSql() throws Exception {
		dialect.beforeApply = () -> database.failing.add("commit");
		database.events.clear();
		final ImportException e = assertThrows(ImportException.class, () -> threeRows().merge());
		assertEquals(ImportException.Reason.COMMIT_FAILED, e.getReason());
		assertEquals(TransactionOutcome.UNKNOWN, e.getResult().getTransactionOutcome());
		assertTrue(e.getResult().isStagingTableRemaining());
		assertTrue(e.getMessage().contains("import_staging"), e.getMessage());
		assertEquals(List.of("commit", "abort", "close"),
				database.events.subList(database.events.size() - 3, database.events.size()));
		assertTrue(stagingExists());
	}

	@Test
	void aFailingCommitOfAPartLeavesTheTargetUnchanged() throws Exception {
		final FileImport settings = threeRows();
		database.failing.add("commit");
		final ImportException e = assertThrows(ImportException.class, settings::merge);
		assertEquals(TransactionOutcome.NOT_REQUIRED, e.getResult().getTransactionOutcome());
		assertTrue(e.getResult().isStagingTableRemaining());
		assertTrue(database.events.contains("abort"));
		assertEquals("", employees());
	}
}
