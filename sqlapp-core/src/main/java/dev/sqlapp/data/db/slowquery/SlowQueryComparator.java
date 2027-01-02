/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;

/**
 * Compares a current {@link SlowQueryReport} against an earlier baseline report
 * without requiring a JDBC connection.
 */
public final class SlowQueryComparator {

	/** Sources that lose the counters of a statement when it leaves the cache. */
	private static final Set<SlowQuerySource> STATEMENT_CACHES = Set.of(SlowQuerySource.V_SQL,
			SlowQuerySource.DB2_PACKAGE_CACHE, SlowQuerySource.M_SQL_PLAN_CACHE,
			SlowQuerySource.OPENGAUSS_UNIQUE_SQL, SlowQuerySource.H2_QUERY_STATISTICS);

	private SlowQueryComparator() {
	}

	/**
	 * Compares {@code current} against {@code baseline}.
	 *
	 * @param baseline earlier report
	 * @param current  current report
	 * @param options  regression thresholds
	 * @return comparison result
	 * @throws SlowQueryException when the reports cannot be compared (different
	 *                            product/source/aggregation, unsupported format
	 *                            version, overlapping interval periods on the same
	 *                            database, or cumulative reports whose database
	 *                            identity is too incomplete to tell whether the
	 *                            baseline must be subtracted)
	 */
	public static SlowQueryComparison compare(SlowQueryReport baseline, SlowQueryReport current,
			SlowQueryComparisonOptions options) {
		Objects.requireNonNull(baseline, "baseline");
		Objects.requireNonNull(current, "current");
		Objects.requireNonNull(options, "options");

		validateCompatibility(baseline, current);

		boolean sameDatabase = baseline.databaseIdentity().isSameAs(current.databaseIdentity());
		Integer baseMajor = parseMajorVersion(baseline.databaseVersion());
		Integer curMajor = parseMajorVersion(current.databaseVersion());
		boolean sameMajorVersion = baseMajor != null && baseMajor.equals(curMajor);

		boolean mayBeSameDatabase = sameDatabase
				|| !isKnownToDiffer(baseline.databaseIdentity(), current.databaseIdentity());
		if (baseline.aggregation() == SlowQueryAggregation.INTERVAL && mayBeSameDatabase) {
			checkIntervalOverlap(baseline, current);
		}
		// Counters do not survive a move to another major version, so only reports of
		// one major version (or an unknown one) can need the baseline subtracted.
		boolean majorVersionChanged = baseMajor != null && curMajor != null && !baseMajor.equals(curMajor);
		if (baseline.aggregation() == SlowQueryAggregation.CUMULATIVE && !sameDatabase && mayBeSameDatabase
				&& !majorVersionChanged) {
			throw unknownIdentityException(baseline, current);
		}

		List<String> warnings = new ArrayList<>();
		if (!baseline.complete() || !current.complete()) {
			warnings.add("One or both reports are incomplete; unmatched statements may be missing rather than new or removed.");
		}
		if (baseline.truncated() || current.truncated()) {
			warnings.add("One or both reports were truncated by maxStatements; unmatched statements may have fallen below the cutoff.");
		}

		Instant statsReset = current.aggregation() == SlowQueryAggregation.CUMULATIVE ? current.periodStart() : null;
		boolean globalResetSinceBaseline = sameDatabase && current.aggregation() == SlowQueryAggregation.CUMULATIVE
				&& statsReset != null && statsReset.isAfter(baseline.reportedAt());
		if (globalResetSinceBaseline) {
			warnings.add("Statistics were reset at " + statsReset
					+ " (after the baseline); current values reflect only the period since the reset.");
		}

		boolean deallocIncreased = false;
		if (sameDatabase && current.aggregation() == SlowQueryAggregation.CUMULATIVE) {
			Long baseDealloc = asLong(baseline.sourceDetails().get("dealloc"));
			Long curDealloc = asLong(current.sourceDetails().get("dealloc"));
			if (baseDealloc != null && curDealloc != null && curDealloc > baseDealloc) {
				deallocIncreased = true;
				warnings.add("PostgreSQL evicted entries since the baseline (dealloc increased from " + baseDealloc
						+ " to " + curDealloc + "); cumulative differences without per-entry stats_since are estimates.");
			}
		}

		Instant effectiveCurrentStart;
		if (current.aggregation() == SlowQueryAggregation.CUMULATIVE && sameDatabase) {
			effectiveCurrentStart = globalResetSinceBaseline ? statsReset : baseline.periodEnd();
		} else {
			effectiveCurrentStart = current.periodStart();
		}

		Duration baselineDuration = durationBetween(baseline.periodStart(), baseline.periodEnd());
		Duration currentDuration = durationBetween(effectiveCurrentStart, current.periodEnd());
		if (isMoreThanTwiceAsLong(baselineDuration, currentDuration)) {
			warnings.add("Measured period lengths differ by more than 2x (baseline=" + baselineDuration + ", current="
					+ currentDuration
					+ "); absolute thresholds (regressionMinExecutions and regressionMinTotalTime) may behave differently.");
		}

		// Step 1: Match by identifier when same database and same major version
		// (excluding unresolved modules)
		Set<Integer> matchedBaseIdx = new HashSet<>();
		Set<Integer> matchedCurIdx = new HashSet<>();
		List<MatchedPair> matchedPairs = new ArrayList<>();

		if (sameDatabase && sameMajorVersion) {
			Map<IdentifierKey, List<Integer>> baseById = new HashMap<>();
			for (int i = 0; i < baseline.statements().size(); i++) {
				SlowQueryStatement s = baseline.statements().get(i);
				if (canMatchByIdentifier(s)) {
					baseById.computeIfAbsent(new IdentifierKey(s.identifier(), s.module(), s.topLevel()),
							k -> new ArrayList<>()).add(i);
				}
			}
			Map<IdentifierKey, List<Integer>> curById = new HashMap<>();
			for (int i = 0; i < current.statements().size(); i++) {
				SlowQueryStatement s = current.statements().get(i);
				if (canMatchByIdentifier(s)) {
					curById.computeIfAbsent(new IdentifierKey(s.identifier(), s.module(), s.topLevel()),
							k -> new ArrayList<>()).add(i);
				}
			}
			for (Map.Entry<IdentifierKey, List<Integer>> entry : curById.entrySet()) {
				List<Integer> curIndices = entry.getValue();
				List<Integer> baseIndices = baseById.get(entry.getKey());
				if (curIndices.size() == 1 && baseIndices != null && baseIndices.size() == 1) {
					int bi = baseIndices.getFirst();
					int ci = curIndices.getFirst();
					matchedBaseIdx.add(bi);
					matchedCurIdx.add(ci);
					matchedPairs.add(new MatchedPair(baseline.statements().get(bi), current.statements().get(ci),
							StatementMatchKind.MATCHED_BY_IDENTIFIER));
				}
			}
		}

		// Step 2: Match remaining statements by unique text fingerprint on both sides
		Map<String, List<Integer>> baseByFp = new HashMap<>();
		for (int i = 0; i < baseline.statements().size(); i++) {
			if (matchedBaseIdx.contains(i)) {
				continue;
			}
			String fp = baseline.statements().get(i).textFingerprint();
			if (fp != null) {
				baseByFp.computeIfAbsent(fp, k -> new ArrayList<>()).add(i);
			}
		}
		Map<String, List<Integer>> curByFp = new HashMap<>();
		for (int i = 0; i < current.statements().size(); i++) {
			if (matchedCurIdx.contains(i)) {
				continue;
			}
			String fp = current.statements().get(i).textFingerprint();
			if (fp != null) {
				curByFp.computeIfAbsent(fp, k -> new ArrayList<>()).add(i);
			}
		}
		for (Map.Entry<String, List<Integer>> entry : curByFp.entrySet()) {
			List<Integer> curIndices = entry.getValue();
			List<Integer> baseIndices = baseByFp.get(entry.getKey());
			if (curIndices.size() == 1 && baseIndices != null && baseIndices.size() == 1) {
				int bi = baseIndices.getFirst();
				int ci = curIndices.getFirst();
				matchedBaseIdx.add(bi);
				matchedCurIdx.add(ci);
				matchedPairs.add(new MatchedPair(baseline.statements().get(bi), current.statements().get(ci),
						StatementMatchKind.MATCHED_BY_TEXT));
			}
		}

		List<SlowQueryStatementComparison> results = new ArrayList<>();
		int regressionCount = 0;
		int belowMinimumCount = 0;
		int notComparableCount = 0;
		int onlyInBaselineCount = 0;
		int onlyInCurrentCount = 0;

		for (MatchedPair pair : matchedPairs) {
			SlowQueryStatementComparison comp = compareMatched(baseline, current, pair.baseline(), pair.current(),
					pair.matchKind(), sameDatabase, statsReset, deallocIncreased, effectiveCurrentStart, options);
			results.add(comp);
			switch (comp.status()) {
			case REGRESSION -> regressionCount++;
			case BELOW_MINIMUM -> belowMinimumCount++;
			case NOT_COMPARABLE -> notComparableCount++;
			default -> {
			}
			}
		}

		for (int i = 0; i < current.statements().size(); i++) {
			if (matchedCurIdx.contains(i)) {
				continue;
			}
			SlowQueryStatement c = current.statements().get(i);
			onlyInCurrentCount++;
			results.add(new SlowQueryStatementComparison(c.identifier(), c.module(), c.topLevel(),
					StatementMatchKind.ONLY_IN_CURRENT, StatementComparisonStatus.ONLY_IN_CURRENT, false, false,
					c.statsSince() != null ? c.statsSince() : effectiveCurrentStart, null, null, null, c.executions(),
					c.totalTimeMs(), c.meanTimeMs(), null, null, null, null, c.totalLogicalReads(), c.textStatus(),
					c.maskedText(), c.textFingerprint(), null));
		}

		for (int i = 0; i < baseline.statements().size(); i++) {
			if (matchedBaseIdx.contains(i)) {
				continue;
			}
			SlowQueryStatement b = baseline.statements().get(i);
			onlyInBaselineCount++;
			results.add(new SlowQueryStatementComparison(b.identifier(), b.module(), b.topLevel(),
					StatementMatchKind.ONLY_IN_BASELINE, StatementComparisonStatus.ONLY_IN_BASELINE, false, false, null,
					b.executions(), b.totalTimeMs(), b.meanTimeMs(), null, null, null, null, null, null,
					b.totalLogicalReads(), null, b.textStatus(), b.maskedText(), b.textFingerprint(), null));
		}

		results.sort(Comparator.comparingInt((SlowQueryStatementComparison c) -> statusOrder(c.status()))
				.thenComparing(
						Comparator.comparingDouble(
								(SlowQueryStatementComparison c) -> c.meanTimeRatio() != null ? c.meanTimeRatio() : -1.0)
								.reversed())
				.thenComparing(
						Comparator.comparingDouble((SlowQueryStatementComparison c) -> c.currentTotalTimeMs() != null
								? c.currentTotalTimeMs()
								: (c.baselineTotalTimeMs() != null ? c.baselineTotalTimeMs() : -1.0)).reversed())
				.thenComparing(SlowQueryStatementComparison::identifier));

		return new SlowQueryComparison(baseline.periodStart(), baseline.periodEnd(), baselineDuration,
				effectiveCurrentStart, current.periodEnd(), currentDuration, sameDatabase, sameMajorVersion, options,
				warnings, regressionCount, belowMinimumCount, notComparableCount, onlyInBaselineCount,
				onlyInCurrentCount, results);
	}

	private static SlowQueryStatementComparison compareMatched(SlowQueryReport baseline, SlowQueryReport current,
			SlowQueryStatement base, SlowQueryStatement cur, StatementMatchKind matchKind, boolean sameDatabase,
			Instant statsReset, boolean deallocIncreased, Instant defaultCurrentStart,
			SlowQueryComparisonOptions options) {

		long curExec;
		double curTotalMs;
		double curMeanMs;
		Long curReads;
		boolean estimate = false;
		boolean resetOccurred = false;
		Instant entryPeriodStart = defaultCurrentStart;
		String note = null;

		if (current.aggregation() == SlowQueryAggregation.CUMULATIVE && sameDatabase) {
			Instant baselineTime = baseline.reportedAt();
			Instant entrySince = cur.statsSince();
			boolean entryReset = entrySince != null && entrySince.isAfter(baselineTime);
			boolean globalReset = statsReset != null && statsReset.isAfter(baselineTime);

			if (entryReset || globalReset) {
				resetOccurred = true;
				entryPeriodStart = entryReset ? entrySince : statsReset;
				curExec = cur.executions();
				curTotalMs = cur.totalTimeMs();
				curMeanMs = cur.meanTimeMs();
				curReads = cur.totalLogicalReads();
			} else {
				boolean resetInfoUnknown = statsReset == null && entrySince == null;
				boolean deallocUncertain = deallocIncreased && entrySince == null;
				long deltaExec = cur.executions() - base.executions();
				double deltaTotalMs = cur.totalTimeMs() - base.totalTimeMs();
				Long deltaReads = (cur.totalLogicalReads() != null && base.totalLogicalReads() != null)
						? cur.totalLogicalReads() - base.totalLogicalReads()
						: null;

				if (deltaExec < 0 || deltaTotalMs < 0.0 || (deltaReads != null && deltaReads < 0)) {
					return notComparable(cur, base, matchKind, false, false, defaultCurrentStart,
							"Cumulative counter decreased without a known reset timestamp.");
				}
				if (deltaExec == 0) {
					return notComparable(cur, base, matchKind, resetInfoUnknown || deallocUncertain, false,
							defaultCurrentStart, "No executions recorded since baseline.");
				}
				if (resetInfoUnknown) {
					estimate = true;
					note = "Reset time is unavailable on this version; difference is an estimate.";
				} else if (deallocUncertain) {
					estimate = true;
					note = "Entry evictions (dealloc) increased since baseline; difference is an estimate.";
				} else if (STATEMENT_CACHES.contains(current.source())) {
					estimate = true;
					note = "Statements can leave the statement cache without a trace; difference is an estimate.";
				}
				curExec = deltaExec;
				curTotalMs = deltaTotalMs;
				curMeanMs = deltaTotalMs / deltaExec;
				curReads = deltaReads;
				entryPeriodStart = baseline.periodEnd();
			}
		} else {
			curExec = cur.executions();
			curTotalMs = cur.totalTimeMs();
			curMeanMs = cur.meanTimeMs();
			curReads = cur.totalLogicalReads();
			if (cur.statsSince() != null) {
				entryPeriodStart = cur.statsSince();
			}
		}

		double baseMeanMs = base.meanTimeMs();
		if (baseMeanMs <= 0.0) {
			return notComparable(cur, base, matchKind, estimate, resetOccurred, entryPeriodStart,
					"Baseline mean time is zero.");
		}

		double ratio = curMeanMs / baseMeanMs;
		double meanDelta = curMeanMs - baseMeanMs;
		double totalDelta = curTotalMs - base.totalTimeMs();

		StatementComparisonStatus status;
		if (ratio >= options.regressionRatio()) {
			boolean meetsMinExec = base.executions() >= options.regressionMinExecutions()
					&& curExec >= options.regressionMinExecutions();
			boolean meetsMinTotal = curTotalMs >= options.regressionMinTotalTimeMs();
			status = (meetsMinExec && meetsMinTotal) ? StatementComparisonStatus.REGRESSION
					: StatementComparisonStatus.BELOW_MINIMUM;
		} else {
			status = StatementComparisonStatus.STABLE;
		}

		return new SlowQueryStatementComparison(cur.identifier(), cur.module(), cur.topLevel(), matchKind, status,
				estimate, resetOccurred, entryPeriodStart, base.executions(), base.totalTimeMs(), baseMeanMs, curExec,
				curTotalMs, curMeanMs, ratio, meanDelta, totalDelta, base.totalLogicalReads(), curReads,
				cur.textStatus(), cur.maskedText(), cur.textFingerprint(), note);
	}

	private static SlowQueryStatementComparison notComparable(SlowQueryStatement cur, SlowQueryStatement base,
			StatementMatchKind matchKind, boolean estimate, boolean resetOccurred, Instant currentPeriodStart,
			String note) {
		return new SlowQueryStatementComparison(cur.identifier(), cur.module(), cur.topLevel(), matchKind,
				StatementComparisonStatus.NOT_COMPARABLE, estimate, resetOccurred, currentPeriodStart,
				base.executions(), base.totalTimeMs(), base.meanTimeMs(), null, null, null, null, null, null,
				base.totalLogicalReads(), null, cur.textStatus(), cur.maskedText(), cur.textFingerprint(), note);
	}

	private static void validateCompatibility(SlowQueryReport baseline, SlowQueryReport current) {
		if (baseline.formatVersion() != SlowQueryReport.FORMAT_VERSION) {
			throw new SlowQueryException("Unsupported baseline report formatVersion: " + baseline.formatVersion()
					+ " (expected " + SlowQueryReport.FORMAT_VERSION + ").");
		}
		if (!baseline.databaseProduct().equals(current.databaseProduct())) {
			throw new SlowQueryException("Cannot compare reports from different database products: baseline="
					+ baseline.databaseProduct() + ", current=" + current.databaseProduct() + ".");
		}
		if (baseline.source() != current.source()) {
			throw new SlowQueryException("Cannot compare reports from different sources: baseline=" + baseline.source()
					+ ", current=" + current.source() + ".");
		}
		if (baseline.aggregation() != current.aggregation()) {
			throw new SlowQueryException("Cannot compare reports with different aggregations: baseline="
					+ baseline.aggregation() + ", current=" + current.aggregation() + ".");
		}
	}

	/**
	 * @return {@code true} when the known parts prove that the identities are of
	 *         two databases; {@code false} when they are equal or a missing part
	 *         leaves it open
	 */
	private static boolean isKnownToDiffer(DatabaseIdentity a, DatabaseIdentity b) {
		if (a.isComplete() && b.isComplete()) {
			return !a.equals(b);
		}
		return differs(a.systemIdentifier(), b.systemIdentifier()) || differs(a.databaseId(), b.databaseId());
	}

	private static boolean differs(String a, String b) {
		return a != null && b != null && !a.equals(b);
	}

	private static SlowQueryException unknownIdentityException(SlowQueryReport baseline, SlowQueryReport current) {
		boolean baselineIncomplete = !baseline.databaseIdentity().isComplete();
		boolean currentIncomplete = !current.databaseIdentity().isComplete();
		String where = baselineIncomplete && currentIncomplete ? "both reports"
				: (baselineIncomplete ? "the baseline report" : "the current report");
		StringBuilder sb = new StringBuilder("Cannot tell whether both reports are from the same database because the "
				+ "database identity is incomplete in " + where
				+ ". Cumulative statistics of one database can only be compared after subtracting the baseline.");
		if (current.source() == SlowQuerySource.PG_STAT_STATEMENTS) {
			sb.append(" Grant the reporting role access to the system identifier: "
					+ "GRANT EXECUTE ON FUNCTION pg_catalog.pg_control_system() TO <role>;");
		}
		if (baselineIncomplete) {
			sb.append(" Then create a new baseline report.");
		}
		return new SlowQueryException(sb.toString());
	}

	private static void checkIntervalOverlap(SlowQueryReport baseline, SlowQueryReport current) {
		Instant bStart = baseline.periodStart();
		Instant bEnd = baseline.periodEnd();
		Instant cStart = current.periodStart();
		Instant cEnd = current.periodEnd();
		if (bStart == null || cStart == null) {
			return;
		}
		// Half-open [start, end): touching (bEnd == cStart or cEnd == bStart) does not overlap.
		if (cStart.isBefore(bEnd) && bStart.isBefore(cEnd)) {
			throw new SlowQueryException("Cannot compare overlapping interval periods unless the reports are "
					+ "known to be from different databases: baseline=["
					+ bStart + ", " + bEnd + "), current=[" + cStart + ", " + cEnd + ").");
		}
	}

	private static boolean canMatchByIdentifier(SlowQueryStatement s) {
		return s.module() == null || s.module().resolved();
	}

	private static Integer parseMajorVersion(String version) {
		if (version == null || version.isBlank()) {
			return null;
		}
		String trimmed = version.trim();
		int end = 0;
		while (end < trimmed.length() && Character.isDigit(trimmed.charAt(end))) {
			end++;
		}
		if (end == 0) {
			return null;
		}
		try {
			return Integer.parseInt(trimmed.substring(0, end));
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static Long asLong(Object value) {
		if (value instanceof Number n) {
			return n.longValue();
		}
		if (value instanceof String s) {
			try {
				return Long.parseLong(s.trim());
			} catch (NumberFormatException ignored) {
			}
		}
		return null;
	}

	private static Duration durationBetween(Instant start, Instant end) {
		if (start == null || end == null || end.isBefore(start)) {
			return null;
		}
		return Duration.between(start, end);
	}

	private static boolean isMoreThanTwiceAsLong(Duration a, Duration b) {
		if (a == null || b == null || a.isZero() || a.isNegative() || b.isZero() || b.isNegative()) {
			return false;
		}
		long aSec = a.toSeconds();
		long bSec = b.toSeconds();
		if (aSec > 0 && bSec > 0) {
			return aSec > bSec * 2L || bSec > aSec * 2L;
		}
		long aMs = a.toMillis();
		long bMs = b.toMillis();
		return aMs > 0 && bMs > 0 && (aMs > bMs * 2L || bMs > aMs * 2L);
	}

	private static int statusOrder(StatementComparisonStatus status) {
		return switch (status) {
		case REGRESSION -> 0;
		case BELOW_MINIMUM -> 1;
		case NOT_COMPARABLE -> 2;
		case STABLE -> 3;
		case ONLY_IN_CURRENT -> 4;
		case ONLY_IN_BASELINE -> 5;
		};
	}

	private record IdentifierKey(String identifier, SlowQueryModule module, Boolean topLevel) {
	}

	private record MatchedPair(SlowQueryStatement baseline, SlowQueryStatement current, StatementMatchKind matchKind) {
	}
}
