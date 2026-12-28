/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;

class SlowQueryComparatorTest {

	private static final DatabaseIdentity PG_DB = new DatabaseIdentity("sys-1", "16384", "app");
	private static final DatabaseIdentity PG_OTHER_DB = new DatabaseIdentity("sys-2", "16384", "app");
	private static final DatabaseIdentity SS_DB = new DatabaseIdentity("sqlserver-db:guid:sales", "srv", "sqlserver");

	@Test
	void coversAllCumulativeComparisonCasesAndThresholds() {
		Instant t0 = Instant.parse("2026-12-25T00:00:00Z");
		Instant t1 = Instant.parse("2026-12-26T00:00:00Z");
		Instant tReset = Instant.parse("2026-12-26T06:00:00Z");
		Instant t2 = Instant.parse("2026-12-26T12:00:00Z");

		// Baseline at t1, no reset since t0
		SlowQueryReport base = pgReport(PG_DB, "17.2", t0, t1, Map.of("dealloc", 0L), List.of(
				// id 1: exact threshold boundary -> baseline 10 calls @ 100ms, delta 10 calls @ 150ms (ratio=1.5, total=1500ms >= 1000ms) => REGRESSION
				pgStmt("1", 10, 1000.0, null, "fp-1"),
				// id 2: ratio 4.0x (100ms -> 400ms) but only 5 calls (< 10) => BELOW_MINIMUM
				pgStmt("2", 5, 500.0, null, "fp-2"),
				// id 3: baseline mean = 0 => NOT_COMPARABLE
				pgStmt("3", 20, 0.0, null, "fp-3"),
				// id 4: per-entry stats_since > baseline.reportedAt => resetOccurred=true, use current as-is
				pgStmt("4", 100, 10_000.0, t0, "fp-4"),
				// id 5: no executions since baseline (deltaExec == 0) => NOT_COMPARABLE
				pgStmt("5", 10, 1000.0, t0, "fp-5"),
				// id 6: only in baseline
				pgStmt("6", 10, 1000.0, t0, "fp-6")));

		SlowQueryReport cur = pgReport(PG_DB, "17.2", t0, t2, Map.of("dealloc", 0L), List.of(
				// id 1: cumulative 20 calls, 2500ms -> delta 10 calls, 1500ms (mean 150ms, ratio 1.5x)
				pgStmt("1", 20, 2500.0, null, "fp-1"),
				// id 2: cumulative 10 calls, 2500ms -> delta 5 calls, 2000ms (mean 400ms, ratio 4.0x, below min exec)
				pgStmt("2", 10, 2500.0, null, "fp-2"),
				// id 3: cumulative 40 calls, 2000ms
				pgStmt("3", 40, 2000.0, null, "fp-3"),
				// id 4: reset at tReset -> current 20 calls, 4000ms (mean 200ms vs 100ms => 2.0x REGRESSION)
				pgStmt("4", 20, 4000.0, tReset, "fp-4"),
				// id 5: unchanged
				pgStmt("5", 10, 1000.0, t0, "fp-5"),
				// id 7: only in current
				pgStmt("7", 50, 50_000.0, t0, "fp-7")));

		SlowQueryComparison comp = SlowQueryComparator.compare(base, cur, SlowQueryComparisonOptions.defaults());
		assertTrue(comp.sameDatabase());
		assertTrue(comp.sameMajorVersion());
		assertEquals(2, comp.regressionCount());
		assertEquals(1, comp.belowMinimumCount());
		assertEquals(2, comp.notComparableCount());
		assertEquals(1, comp.onlyInBaselineCount());
		assertEquals(1, comp.onlyInCurrentCount());
		assertTrue(comp.hasRegressions());

		SlowQueryStatementComparison c1 = find(comp, "1");
		assertEquals(StatementComparisonStatus.REGRESSION, c1.status());
		assertEquals(StatementMatchKind.MATCHED_BY_IDENTIFIER, c1.matchKind());
		assertEquals(1.5, c1.meanTimeRatio(), 0.0001);
		assertEquals(10L, c1.currentExecutions());
		assertEquals(1500.0, c1.currentTotalTimeMs(), 0.001);
		assertFalse(c1.resetOccurred());
		assertFalse(c1.estimate());

		SlowQueryStatementComparison c2 = find(comp, "2");
		assertEquals(StatementComparisonStatus.BELOW_MINIMUM, c2.status());

		SlowQueryStatementComparison c3 = find(comp, "3");
		assertEquals(StatementComparisonStatus.NOT_COMPARABLE, c3.status());
		assertTrue(c3.note().contains("zero"));

		SlowQueryStatementComparison c4 = find(comp, "4");
		assertEquals(StatementComparisonStatus.REGRESSION, c4.status());
		assertTrue(c4.resetOccurred());
		assertEquals(tReset, c4.currentPeriodStart());
		assertEquals(20L, c4.currentExecutions());
		assertEquals(2.0, c4.meanTimeRatio(), 0.0001);

		SlowQueryStatementComparison c5 = find(comp, "5");
		assertEquals(StatementComparisonStatus.NOT_COMPARABLE, c5.status());
	}

	@Test
	void handlesUnknownResetAndDeallocIncreaseOnCumulativeSources() {
		Instant t1 = Instant.parse("2026-12-26T00:00:00Z");
		Instant t2 = Instant.parse("2026-12-26T12:00:00Z");

		// PG 13: periodStart (stats_reset) is null
		SlowQueryReport base13 = pgReport(PG_DB, "13.15", null, t1, Map.of(), List.of(
				pgStmt("1", 10, 1000.0, null, "fp-1"),
				pgStmt("2", 50, 5000.0, null, "fp-2")));
		SlowQueryReport cur13 = pgReport(PG_DB, "13.15", null, t2, Map.of(), List.of(
				pgStmt("1", 20, 3000.0, null, "fp-1"), // increased -> estimate
				pgStmt("2", 10, 2000.0, null, "fp-2"))); // decreased -> NOT_COMPARABLE

		SlowQueryComparison comp13 = SlowQueryComparator.compare(base13, cur13, SlowQueryComparisonOptions.defaults());
		SlowQueryStatementComparison c1 = find(comp13, "1");
		assertEquals(StatementComparisonStatus.REGRESSION, c1.status());
		assertTrue(c1.estimate());
		SlowQueryStatementComparison c2 = find(comp13, "2");
		assertEquals(StatementComparisonStatus.NOT_COMPARABLE, c2.status());

		// PG 16: dealloc increased from 0 to 5
		Instant t0 = Instant.parse("2026-12-25T00:00:00Z");
		SlowQueryReport base16 = pgReport(PG_DB, "16.4", t0, t1, Map.of("dealloc", 0L),
				List.of(pgStmt("1", 10, 1000.0, null, "fp-1")));
		SlowQueryReport cur16 = pgReport(PG_DB, "16.4", t0, t2, Map.of("dealloc", 5L),
				List.of(pgStmt("1", 25, 2500.0, null, "fp-1")));

		SlowQueryComparison comp16 = SlowQueryComparator.compare(base16, cur16, SlowQueryComparisonOptions.defaults());
		assertTrue(find(comp16, "1").estimate());
		assertTrue(comp16.warnings().stream().anyMatch(w -> w.contains("dealloc")));
	}

	@Test
	void matchesByTextAcrossMajorVersionsAndExcludesUnresolvedModulesFromIdMatching() {
		Instant t0 = Instant.parse("2026-12-25T00:00:00Z");
		Instant t1 = Instant.parse("2026-12-26T00:00:00Z");
		Instant t2 = Instant.parse("2026-12-27T00:00:00Z");

		// Different DB & major version (PG 16 -> PG 17): no subtraction, matched by unique text fingerprint
		SlowQueryReport base = pgReport(PG_DB, "16.4", t0, t1, Map.of(), List.of(
				pgStmt("100", 20, 2000.0, null, "fp-unique"),
				pgStmt("101", 20, 2000.0, null, "fp-dup"),
				pgStmt("102", 20, 2000.0, null, "fp-dup")));
		SlowQueryReport cur = pgReport(PG_OTHER_DB, "17.2", t1, t2, Map.of(), List.of(
				pgStmt("999", 20, 4000.0, null, "fp-unique"),
				pgStmt("998", 20, 4000.0, null, "fp-dup")));

		SlowQueryComparison comp = SlowQueryComparator.compare(base, cur, SlowQueryComparisonOptions.defaults());
		assertFalse(comp.sameDatabase());
		assertFalse(comp.sameMajorVersion());
		SlowQueryStatementComparison matched = find(comp, "999");
		assertEquals(StatementMatchKind.MATCHED_BY_TEXT, matched.matchKind());
		assertEquals(StatementComparisonStatus.REGRESSION, matched.status());
		assertEquals(2.0, matched.meanTimeRatio(), 0.0001);
		// Duplicate fingerprint on baseline must not match
		assertEquals(StatementComparisonStatus.ONLY_IN_CURRENT, find(comp, "998").status());

		// Unresolved module on SQL Server must not match by identifier even on same DB & major version
		SlowQueryStatement ssBaseUnresolved = new SlowQueryStatement("0xaa", new SlowQueryModule(null, null, "901"),
				null, 20, 2000.0, 100.0, 200.0, 500.0, 25.0, 100L, 5.0, 0L, 0L, 1, 1, null,
				StatementTextStatus.DISCARDED, null, null);
		SlowQueryStatement ssCurUnresolved = new SlowQueryStatement("0xaa", new SlowQueryModule(null, null, "901"),
				null, 20, 4000.0, 200.0, 300.0, 800.0, 40.0, 200L, 10.0, 0L, 0L, 1, 1, null,
				StatementTextStatus.DISCARDED, null, null);
		SlowQueryReport ssBase = ssReport(t0, t1, List.of(ssBaseUnresolved));
		SlowQueryReport ssCur = ssReport(t1, t2, List.of(ssCurUnresolved));
		SlowQueryComparison ssComp = SlowQueryComparator.compare(ssBase, ssCur, SlowQueryComparisonOptions.defaults());
		assertEquals(0, ssComp.regressionCount());
		assertEquals(1, ssComp.onlyInBaselineCount());
		assertEquals(1, ssComp.onlyInCurrentCount());
	}

	@Test
	void allowsTouchingIntervalsRejectsOverlappingAndWarnsOnLengthMismatch() {
		Instant t0 = Instant.parse("2026-12-25T00:00:00Z");
		Instant t1 = Instant.parse("2026-12-26T00:00:00Z"); // 24h
		Instant t2 = Instant.parse("2026-12-26T01:00:00Z"); // 1h (touching t1)

		SlowQueryReport base = ssReport(t0, t1, List.of());
		SlowQueryReport touching = ssReport(t1, t2, List.of());
		SlowQueryComparison comp = SlowQueryComparator.compare(base, touching, SlowQueryComparisonOptions.defaults());
		assertEquals(Duration.ofHours(24), comp.baselineDuration());
		assertEquals(Duration.ofHours(1), comp.currentDuration());
		assertTrue(comp.warnings().stream().anyMatch(w -> w.contains("2x")));

		// Overlapping by 1 second must fail
		SlowQueryReport overlapping = ssReport(t1.minusSeconds(1), t2, List.of());
		assertThrows(SlowQueryException.class,
				() -> SlowQueryComparator.compare(base, overlapping, SlowQueryComparisonOptions.defaults()));

		// Different product/source/aggregation must fail
		SlowQueryReport pg = pgReport(PG_DB, "17.2", t1, t2, Map.of(), List.of());
		assertThrows(SlowQueryException.class,
				() -> SlowQueryComparator.compare(base, pg, SlowQueryComparisonOptions.defaults()));
	}

	@Test
	void rejectsCumulativeComparisonWhenIdentityIsTooIncomplete() {
		Instant t0 = Instant.parse("2026-12-25T00:00:00Z");
		Instant t1 = Instant.parse("2026-12-26T00:00:00Z");
		Instant t2 = Instant.parse("2026-12-26T12:00:00Z");
		DatabaseIdentity noSystemId = new DatabaseIdentity(null, "16384", "app");
		// Really 100 ms -> 280 ms per call, but only 1.36x without subtraction
		List<SlowQueryStatement> before = List.of(pgStmt("1", 1000, 100_000.0, null, "fp-1"));
		List<SlowQueryStatement> after = List.of(pgStmt("1", 1250, 170_000.0, null, "fp-1"));

		for (DatabaseIdentity[] pair : new DatabaseIdentity[][] { { noSystemId, noSystemId }, { PG_DB, noSystemId },
				{ noSystemId, PG_DB }, { DatabaseIdentity.UNKNOWN, PG_DB } }) {
			SlowQueryReport base = pgReport(pair[0], "17.2", t0, t1, Map.of(), before);
			SlowQueryReport cur = pgReport(pair[1], "17.2", t0, t2, Map.of(), after);
			SlowQueryException ex = assertThrows(SlowQueryException.class,
					() -> SlowQueryComparator.compare(base, cur, SlowQueryComparisonOptions.defaults()));
			assertTrue(ex.getMessage().contains("pg_control_system()"), ex.getMessage());
			assertEquals(!pair[0].isComplete(), ex.getMessage().contains("new baseline"), ex.getMessage());
		}

		// The same statistics with a complete identity are the regression that was hidden
		assertEquals(1, SlowQueryComparator.compare(pgReport(PG_DB, "17.2", t0, t1, Map.of(), before),
				pgReport(PG_DB, "17.2", t0, t2, Map.of(), after), SlowQueryComparisonOptions.defaults())
				.regressionCount());

		// Known to be different databases: another database id, or another major version
		assertFalse(SlowQueryComparator.compare(pgReport(noSystemId, "17.2", t0, t1, Map.of(), before),
				pgReport(new DatabaseIdentity(null, "99999", "app"), "17.2", t0, t2, Map.of(), after),
				SlowQueryComparisonOptions.defaults()).sameDatabase());
		assertFalse(SlowQueryComparator.compare(pgReport(noSystemId, "16.4", t0, t1, Map.of(), before),
				pgReport(noSystemId, "17.2", t0, t2, Map.of(), after), SlowQueryComparisonOptions.defaults())
				.sameDatabase());
	}

	@Test
	void rejectsOverlappingIntervalsWhenIdentityIsUnknown() {
		Instant t0 = Instant.parse("2026-12-25T00:00:00Z");
		Instant t1 = Instant.parse("2026-12-26T00:00:00Z");
		Instant t2 = Instant.parse("2026-12-26T01:00:00Z");
		SlowQueryReport base = ssReport(DatabaseIdentity.UNKNOWN, t0, t1, List.of());
		SlowQueryReport overlapping = ssReport(DatabaseIdentity.UNKNOWN, t1.minusSeconds(1), t2, List.of());
		assertThrows(SlowQueryException.class,
				() -> SlowQueryComparator.compare(base, overlapping, SlowQueryComparisonOptions.defaults()));

		SlowQueryReport touching = ssReport(DatabaseIdentity.UNKNOWN, t1, t2, List.of());
		assertFalse(SlowQueryComparator.compare(base, touching, SlowQueryComparisonOptions.defaults()).sameDatabase());
	}

	private static SlowQueryStatementComparison find(SlowQueryComparison comp, String id) {
		return comp.statements().stream().filter(s -> s.identifier().equals(id)).findFirst().orElseThrow();
	}

	private static SlowQueryReport pgReport(DatabaseIdentity id, String version, Instant start, Instant end,
			Map<String, Object> details, List<SlowQueryStatement> stmts) {
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "PostgreSQL", version, id, end,
				SlowQuerySource.PG_STAT_STATEMENTS, details, SlowQueryAggregation.CUMULATIVE, start, end, 8192, true,
				List.of(), false, stmts.size(), 1000.0, null, stmts);
	}

	private static SlowQueryReport ssReport(Instant start, Instant end, List<SlowQueryStatement> stmts) {
		return ssReport(SS_DB, start, end, stmts);
	}

	private static SlowQueryReport ssReport(DatabaseIdentity id, Instant start, Instant end,
			List<SlowQueryStatement> stmts) {
		return new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "Microsoft SQL Server", "16.0.1000.6", id, end,
				SlowQuerySource.QUERY_STORE, Map.of("actualState", "READ_WRITE"), SlowQueryAggregation.INTERVAL, start,
				end, 8192, true, List.of(), false, stmts.size(), 1000.0, null, stmts);
	}

	private static SlowQueryStatement pgStmt(String id, long calls, double totalMs, Instant statsSince, String fp) {
		double mean = calls > 0 ? totalMs / calls : 0.0;
		return new SlowQueryStatement(id, null, true, calls, totalMs, mean, mean, null, null, calls * 10, 10.0, null,
				null, null, null, statsSince, StatementTextStatus.SHOWN, "SELECT * FROM t WHERE id = ?", fp);
	}
}
