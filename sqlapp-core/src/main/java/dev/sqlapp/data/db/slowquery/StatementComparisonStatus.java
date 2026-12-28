/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

/**
 * Classification of a statement in a baseline comparison.
 */
public enum StatementComparisonStatus {
	/** Reached ratio, minimum executions on both sides, and minimum current total time. */
	REGRESSION,
	/** Reached regressionRatio but did not reach minimum executions or minimum total time. */
	BELOW_MINIMUM,
	/** Comparable and below regressionRatio. */
	STABLE,
	/** Could not be compared (for example baseline mean is zero or cumulative values decreased without reset info). */
	NOT_COMPARABLE,
	/** Present only in the baseline report. Never a regression. */
	ONLY_IN_BASELINE,
	/** Present only in the current report. Never a regression. */
	ONLY_IN_CURRENT
}
