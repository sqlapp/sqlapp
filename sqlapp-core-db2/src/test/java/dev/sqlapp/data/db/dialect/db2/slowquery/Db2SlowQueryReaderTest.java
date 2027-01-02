/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.slowquery;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.db2.slowquery.Db2SlowQueryReader.Database;
import dev.sqlapp.data.db.dialect.db2.slowquery.Db2SlowQueryReader.CacheRow;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryComparator;
import dev.sqlapp.data.db.slowquery.SlowQueryComparisonOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class Db2SlowQueryReaderTest {
	private static final Instant START = Instant.parse("2026-12-31T00:00:00Z");
	private static final Instant BASELINE = Instant.parse("2027-01-01T00:00:00Z");
	private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");
	private static final SlowQueryReadOptions DEFAULTS = SlowQueryReadOptions.defaults();
	private static final Database DATABASE = new Database(new DatabaseIdentity("db2:host:db2inst1", "created", "TEST"),
			"11.5.8.0", START);

	@Test
	void supportedFrom115() {
		for (int[] v : new int[][] { { 11, 5 }, { 12, 1 } }) {
			assertInstanceOf(Db2SlowQueryReader.class,
					DialectResolver.getInstance().getDialect("DB2", v[0], v[1], null).createSlowQueryReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("DB2", 11, 1, null).createSlowQueryReader());
	}

	@Test
	void parsesVersionAndTime() {
		assertEquals("11.5.8.0", Db2SlowQueryReader.version("DB2 v11.5.8.0"));
		assertEquals(Instant.parse("2027-01-01T01:02:03.123456Z"),
				Db2SlowQueryReader.instant("2027-01-01 01:02:03.123456"));
		assertNull(Db2SlowQueryReader.instant(null));
	}

	@Test
	void buildsReportWithMaskedText() {
		var report = Db2SlowQueryReader.buildReport(DATABASE, NOW,
				List.of(row("SELECT 1 /* a /* 'b' */ c */ FROM T#1 WHERE N = 'SECRET'", 4, 8, START, 0),
						row(null, 1, 0, START, 0)),
				DEFAULTS);
		var first = report.statements().getFirst();
		assertEquals("SELECT ?   FROM T#1 WHERE N = ?", first.maskedText());
		assertEquals(2.0, first.meanTimeMs());
		assertEquals(1.5, first.totalCpuTimeMs());
		assertEquals(StatementTextStatus.DISCARDED, report.statements().getLast().textStatus());
		assertTrue(report.truncated());
		assertFalse(report.complete());
		assertNull(report.totalMeasuredTimeMs());
	}

	@Test
	void executionsWithoutMetricsMakeTheReportIncomplete() {
		var options = new SlowQueryReadOptions(null, 10, StatementTextMode.NONE, Duration.ofSeconds(60));
		var report = Db2SlowQueryReader.buildReport(DATABASE, NOW, List.of(row(null, 1, 1, START, 7)), options);
		assertEquals(1, report.incompleteReasons().size());
		assertTrue(report.incompleteReasons().getFirst().startsWith("7 execution(s)"));
		assertFalse(Db2SlowQueryReader.statementsSql(false, 10).contains("STMT_TEXT"));
	}

	@Test
	void subtractsTheBaselineUnlessTheEntryIsNew() {
		var baseline = Db2SlowQueryReader.buildReport(DATABASE, BASELINE, List.of(row("SELECT 1", 10, 10, START, 0)),
				DEFAULTS);
		var grown = compare(baseline, row("SELECT 1", 30, 50, START, 0));
		assertEquals(20L, grown.currentExecutions());
		assertTrue(grown.estimate());
		var restarted = compare(baseline, row("SELECT 1", 30, 50, BASELINE.plusSeconds(1), 0));
		assertEquals(30L, restarted.currentExecutions());
		assertTrue(restarted.resetOccurred());
	}

	private static dev.sqlapp.data.db.slowquery.SlowQueryStatementComparison compare(
			dev.sqlapp.data.db.slowquery.SlowQueryReport baseline, CacheRow row) {
		return SlowQueryComparator.compare(baseline,
				Db2SlowQueryReader.buildReport(DATABASE, NOW, List.of(row), DEFAULTS),
				SlowQueryComparisonOptions.defaults()).statements().getFirst();
	}

	private static CacheRow row(String text, long executions, long millis, Instant since, long unmetered) {
		return new CacheRow("-42", text, executions, millis, millis, 1500, 100, since, 3, unmetered);
	}
}
