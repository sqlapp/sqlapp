/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.mysql.slowquery.MySqlSlowQueryReader.DigestRow;
import dev.sqlapp.data.db.dialect.mysql.slowquery.MySqlSlowQueryReader.Settings;
import dev.sqlapp.data.db.slowquery.SlowQueryComparator;
import dev.sqlapp.data.db.slowquery.SlowQueryComparisonOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class MySqlSlowQueryReaderTest {

	private static final Instant START = Instant.parse("2026-12-25T00:00:00Z");
	private static final Instant BASELINE = Instant.parse("2026-12-26T00:00:00Z");
	private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

	@Test
	void supportedVersions() {
		for (int[] version : new int[][] { { 5, 7, 44 }, { 8, 0, 0 }, { 8, 0, 46 }, { 8, 4, 0 }, { 9, 5, 0 } }) {
			assertInstanceOf(MySqlSlowQueryReader.class, DialectResolver.getInstance()
					.getDialect("MySQL", version[0], version[1], version[2]).createSlowQueryReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("MySQL", 5, 6, 40).createSlowQueryReader());
	}

	@Test
	void readsOnlyWhatTheServerCollects() {
		assertFalse(MySqlSlowQueryReader.statementsSql(false, true).contains("SUM_CPU_TIME"));
		assertTrue(MySqlSlowQueryReader.statementsSql(true, true).contains("SUM_CPU_TIME"));
		assertFalse(MySqlSlowQueryReader.statementsSql(true, false).contains("DIGEST_TEXT"));
	}

	@Test
	void buildsReportOfOneDatabase() {
		SlowQueryReport report = report("shop", NOW, START, List.of(
				row("d1", "SELECT `id` FROM `t1` WHERE `id` = ? ", 4, 100.0, null, 1, START),
				row("d2", "SELECT `we`ird` FROM `t`", 2, 300.0, 40.0, 0, START),
				row(null, null, 7, 1234.4, null, 0, START)), SlowQueryReadOptions.defaults());

		assertEquals(START, report.periodStart());
		assertEquals(400.0, report.totalMeasuredTimeMs(), 0.001);
		assertEquals(2, report.statements().size(), "the row without a digest is not a statement");
		assertFalse(report.complete());
		assertTrue(report.incompleteReasons().stream()
				.anyMatch(r -> r.contains("7 execution(s) with 1234 ms") && r.contains("digests_size=100")));

		SlowQueryStatement ambiguous = report.statements().getFirst();
		assertEquals("d2", ambiguous.identifier());
		assertEquals(StatementTextStatus.NOT_MASKABLE, ambiguous.textStatus());
		assertEquals(20.0, ambiguous.meanCpuTimeMs(), 0.001);

		SlowQueryStatement plain = report.statements().getLast();
		assertEquals("SELECT `id` FROM `t1` WHERE `id` = ? ", plain.maskedText());
		assertEquals(25.0, plain.meanTimeMs(), 0.001);
		assertEquals(1L, plain.failedExecutions());
		assertNull(plain.abortedExecutions());
		assertNull(plain.totalCpuTimeMs());
		assertNull(plain.totalLogicalReads());
	}

	@Test
	void omitsTextAndLimitsStatements() {
		SlowQueryReadOptions options = new SlowQueryReadOptions(null, 1, StatementTextMode.NONE, Duration.ofSeconds(60));
		SlowQueryReport report = report("shop", NOW, START,
				List.of(row("d1", null, 1, 1.0, null, 0, START), row("d2", null, 1, 2.0, null, 0, START)), options);
		assertTrue(report.complete());
		assertTrue(report.truncated());
		assertEquals(2, report.totalStatementCount());
		assertEquals("d2", report.statements().getFirst().identifier());
		assertEquals(StatementTextStatus.NOT_REQUESTED, report.statements().getFirst().textStatus());
	}

	@Test
	void comparesByDatabaseAndDetectsTruncation() {
		SlowQueryReport baseline = report("shop", BASELINE, START, List.of(row("d1", "SELECT ?", 10, 1000.0, null, 0, START)),
				SlowQueryReadOptions.defaults());

		SlowQueryStatementComparison grown = compare(baseline,
				report("shop", NOW, START, List.of(row("d1", "SELECT ?", 30, 5000.0, null, 0, START)),
						SlowQueryReadOptions.defaults()));
		assertEquals(20L, grown.currentExecutions());
		assertFalse(grown.resetOccurred());
		assertFalse(grown.estimate());

		// More executions than in the baseline, so only FIRST_SEEN shows that counting started again
		Instant truncated = BASELINE.plusSeconds(60);
		SlowQueryStatementComparison again = compare(baseline,
				report("shop", NOW, truncated, List.of(row("d1", "SELECT ?", 30, 5000.0, null, 0, truncated)),
						SlowQueryReadOptions.defaults()));
		assertTrue(again.resetOccurred());
		assertEquals(30L, again.currentExecutions());

		// Another database of the same server is not subtracted
		assertFalse(SlowQueryComparator.compare(baseline,
				report("other", NOW, START, List.of(), SlowQueryReadOptions.defaults()),
				SlowQueryComparisonOptions.defaults()).sameDatabase());
	}

	private static SlowQueryStatementComparison compare(SlowQueryReport baseline, SlowQueryReport current) {
		return SlowQueryComparator.compare(baseline, current, SlowQueryComparisonOptions.defaults()).statements()
				.getFirst();
	}

	private static SlowQueryReport report(String schema, Instant at, Instant since, List<DigestRow> rows,
			SlowQueryReadOptions options) {
		return MySqlSlowQueryReader.buildReport(new Settings("MySQL", "mysql-server:uuid-1", schema, "8.4.0", 100), since, at, rows,
				List.of(), options);
	}

	private static DigestRow row(String digest, String text, long executions, double totalMs, Double cpuMs, long errors,
			Instant firstSeen) {
		return new DigestRow(digest, text, executions, totalMs, totalMs, cpuMs, errors, firstSeen);
	}
}
