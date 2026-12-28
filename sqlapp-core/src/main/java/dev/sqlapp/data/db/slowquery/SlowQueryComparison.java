/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Result of comparing a current {@link SlowQueryReport} against an earlier
 * baseline report.
 */
public record SlowQueryComparison(Instant baselinePeriodStart, Instant baselinePeriodEnd, Duration baselineDuration,
		Instant currentPeriodStart, Instant currentPeriodEnd, Duration currentDuration, boolean sameDatabase,
		boolean sameMajorVersion, SlowQueryComparisonOptions options, List<String> warnings, int regressionCount,
		int belowMinimumCount, int notComparableCount, int onlyInBaselineCount, int onlyInCurrentCount,
		List<SlowQueryStatementComparison> statements) {

	public SlowQueryComparison {
		Objects.requireNonNull(baselinePeriodEnd, "baselinePeriodEnd");
		Objects.requireNonNull(currentPeriodEnd, "currentPeriodEnd");
		Objects.requireNonNull(options, "options");
		warnings = warnings == null ? List.of() : List.copyOf(warnings);
		statements = statements == null ? List.of() : List.copyOf(statements);
	}

	/**
	 * @return {@code true} when at least one statement is classified as
	 *         {@link StatementComparisonStatus#REGRESSION}
	 */
	public boolean hasRegressions() {
		return regressionCount > 0;
	}
}
