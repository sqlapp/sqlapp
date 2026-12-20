/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.jdbc.client.FileImport;
import com.sqlapp.jdbc.client.ImportException;
import com.sqlapp.jdbc.client.ImportResult;
import com.sqlapp.jdbc.client.ImportRoute;
import com.sqlapp.jdbc.client.SqlappJdbcClient;
import com.sqlapp.jdbc.client.StagingMode;
import com.sqlapp.jdbc.client.TransactionOutcome;

/** File import on real servers: routes, transactions and the staging table. */
abstract class FileImportServerTest extends SqlappJdbcServerTest {

	@TempDir
	Path directory;

	/** Route of merge and update without a staging setting. */
	abstract ImportRoute defaultRoute();

	/** Whether the staging table is loaded with the direct load of the database. */
	abstract boolean directLoad();

	/** Whether the default collation of the database ignores case. */
	abstract boolean ignoresCase();

	protected FileImport importing(final SqlappJdbcClient jdbc, final String csv) {
		try {
			return jdbc.importFile(Files.writeString(directory.resolve("emp.csv"), csv)).into(Emp.class);
		} catch (final java.io.IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	protected long count(final String prefix) {
		return client
				.sql("SELECT COUNT(*) FROM " + quoted("JC_EMP") + " WHERE " + quoted("CODE") + " LIKE /*prefix*/'x'")
				.param("prefix", prefix + "%").query(Long.class).single();
	}

	private static String rows(final String prefix, final int count, final String last) {
		final StringBuilder csv = new StringBuilder("code,name,deptId\n");
		for (int i = 1; i <= count; i++) {
			csv.append(prefix).append(i).append(",n").append(i).append(",1\n");
		}
		return csv.append(last).toString();
	}

	@Test
	void importInsertsTypedValues() {
		final ImportResult result = importing(client, """
				code,name,deptId,salary,hiredAt
				FA1,日本語,1,1234.50,2026-01-02 03:04:05.123456
				FA2,,,,
				""").insert();
		assertEquals(ImportRoute.BULK_INSERT, result.getRoute());
		assertEquals(TransactionOutcome.COMMITTED, result.getTransactionOutcome());
		final Emp emp = find("FA1");
		assertEquals("日本語", emp.name);
		assertEquals(0, new BigDecimal("1234.50").compareTo(emp.salary));
		assertEquals(LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123456000), emp.hiredAt);
		assertNull(find("FA2").name);
		assertNull(find("FA2").deptId);
	}

	@Test
	void importMergesByAnotherKey() {
		client.insert(new Emp(null, "FB1", "old"));
		final Long id = find("FB1").id;
		final ImportResult result = importing(client, "code,name\nFB1,new\nFB2,added\n").matchKey("code").merge();
		assertEquals(defaultRoute(), result.getRoute(), result.getDiagnostics().toString());
		assertEquals("new", find("FB1").name);
		assertEquals(id, find("FB1").id);
		assertEquals(1, find("FB1").deptId);
		assertEquals("added", find("FB2").name);
		importing(client, "code,name\nFB1,changed\nFB9,absent\n").matchKey("code").update();
		assertEquals("changed", find("FB1").name);
		assertNull(find("FB9"));
		final ImportResult byId = importing(client, "id,name\n" + id + ",byId\n").update();
		assertEquals(1, byId.getReadRows());
		assertEquals("byId", find("FB1").name);
	}

	@Test
	void importKeepsThePrimaryKeyOfExistingRows() {
		client.insert(new Emp(null, "FC1", "old"));
		final Long id = find("FC1").id;
		importing(client, "id,code,name\n900001,FC1,new\n900002,FC2,added\n").keepIdentity().matchKey("code")
				.staging(StagingMode.REQUIRED).merge();
		assertEquals(id, find("FC1").id);
		assertEquals("new", find("FC1").name);
		assertEquals(900002L, find("FC2").id);
	}

	@Test
	void importLoadsAStagingTable() {
		final ImportResult result = importing(client, rows("FD", 1200, "")).matchKey("code")
				.staging(StagingMode.REQUIRED).stagingCommitRows(500).merge();
		assertEquals(directLoad(), result.isDirectLoad());
		assertEquals(directLoad() ? 0 : 3, result.getStagingCommits());
		assertTrue(result.isKeyCollationChecked());
		assertFalse(result.isStagingTableRemaining());
		assertEquals(1200, count("FD"));
		// Other tests use fixed ids, which these generated ones could occupy.
		client.sql("DELETE FROM " + quoted("JC_EMP") + " WHERE " + quoted("CODE") + " LIKE 'FD%'").update();
	}

	/** The last record violates the foreign key. */
	@Test
	void aFailedImportChangesNothing() {
		final String csv = rows("FE", 1200, "FE0,n,999\n");
		for (final StagingMode mode : List.of(StagingMode.AUTO, StagingMode.REQUIRED)) {
			final ImportException e = assertThrows(ImportException.class,
					() -> importing(client, csv).matchKey("code").staging(mode).merge());
			assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome(), e.toString());
			assertFalse(e.getResult().isStagingTableRemaining(), e.toString());
			assertEquals(0, count("FE"));
		}
		final ImportException e = assertThrows(ImportException.class, () -> importing(client, csv).insert());
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		// The reason, which some drivers keep in the next exception of a batch.
		assertTrue(e.getMessage().matches("(?is).*(foreign|constraint|referential|-530).*"), e.getMessage());
		assertEquals(0, count("FE"));
	}

	@Test
	void importJoinsATransaction() {
		assertThrows(IllegalStateException.class, () -> client.inTransaction(tx -> {
			assertEquals(TransactionOutcome.PENDING,
					importing(tx, "code,name\nFF1,a\n").matchKey("code").merge().getTransactionOutcome());
			importing(tx, "code,name\nFF2,a\n").insert();
			throw new IllegalStateException("roll back");
		}));
		assertEquals(0, count("FF"));
		client.inTransaction(tx -> importing(tx, "code,name\nFF1,a\n").matchKey("code").merge());
		assertEquals(1, count("FF"));
	}

	@Test
	void keysEqualInTheCollationAreRefused() {
		final FileImport settings = importing(client, "code,name\nFGa,1\nFGA,2\n").matchKey("code")
				.staging(StagingMode.REQUIRED);
		if (ignoresCase()) {
			final ImportException e = assertThrows(ImportException.class, settings::merge);
			assertEquals(ImportException.Reason.DUPLICATE_KEY, e.getReason(), e.toString());
			assertEquals(0, count("FG"));
		} else {
			settings.merge();
			assertEquals(2, count("FG"));
		}
	}

	@Test
	void importWithoutAStagingTable() {
		client.insert(new Emp(null, "FH1", "old"));
		final ImportResult result = importing(client, "code,name\nFH1,new\nFH2,added\n").matchKey("code")
				.staging(StagingMode.NONE).merge();
		assertEquals(ImportRoute.JDBC_BATCH, result.getRoute());
		assertNull(result.getStagingTable());
		assertEquals("new", find("FH1").name);
		assertEquals("added", find("FH2").name);
	}

	/**
	 * Measurement without a time limit, run only with
	 * {@code -PimportRows=<rows>,<rows for JDBC batches and split loads>}.
	 */
	@Test
	@EnabledIfSystemProperty(named = "sqlapp.test.import.rows", matches = "\\d+,\\d+")
	void measureImport() throws Exception {
		final String[] sizes = System.getProperty("sqlapp.test.import.rows").split(",");
		final Path large = measured(Integer.parseInt(sizes[0]));
		measure("insert", large, false, FileImport::insert);
		measure("merge all matching", large, true, settings -> settings.matchKey("code").merge());
		measure("merge all new", large, false, settings -> settings.matchKey("code").merge());
		final Path small = measured(Integer.parseInt(sizes[1]));
		measure("merge all new, no staging", small, false,
				settings -> settings.matchKey("code").staging(StagingMode.NONE).merge());
		for (final int rows : new int[] { 1_000, 10_000, 100_000 }) {
			measure("staging commit " + rows, small, false, settings -> settings.matchKey("code")
					.staging(StagingMode.REQUIRED).stagingCommitRows(rows).merge());
		}
		ddl(truncate());
	}

	String truncate() {
		return "TRUNCATE TABLE " + quoted("JC_EMP");
	}

	private Path measured(final int rows) throws java.io.IOException {
		final Path path = directory.resolve("rows" + rows + ".csv");
		try (var writer = Files.newBufferedWriter(path)) {
			writer.write("code,name,deptId,salary,hiredAt\n");
			for (int i = 1; i <= rows; i++) {
				writer.write("M" + i + ",employee name " + i + ",1," + i % 100_000 + ".25,2026-01-02 03:04:05\n");
			}
		}
		return path;
	}

	private void measure(final String name, final Path path, final boolean keep,
			final java.util.function.Function<FileImport, ImportResult> operation) throws Exception {
		if (!keep) {
			ddl(truncate());
		}
		final var pools = java.lang.management.ManagementFactory.getMemoryPoolMXBeans().stream()
				.filter(pool -> pool.getType() == java.lang.management.MemoryType.HEAP).toList();
		System.gc();
		pools.forEach(java.lang.management.MemoryPoolMXBean::resetPeakUsage);
		final long started = System.nanoTime();
		String outcome;
		try {
			final ImportResult result = operation.apply(client.importFile(path).into(Emp.class));
			outcome = result.getRoute() + " rows=" + result.getReadRows() + " direct=" + result.isDirectLoad()
					+ " commits=" + result.getStagingCommits();
		} catch (final ImportException e) {
			outcome = "FAILED " + e.getReason() + " " + e.getMessage();
		}
		final long elapsed = System.nanoTime() - started;
		final long peak = pools.stream().mapToLong(pool -> pool.getPeakUsage().getUsed()).sum();
		System.out.printf("MEASURE %s | %s | %s | %.1f s | peak heap %d MiB | file %d MiB%n",
				getClass().getSimpleName(), name, outcome, elapsed / 1e9, peak >> 20, Files.size(path) >> 20);
	}
}
