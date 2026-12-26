/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.time.Duration;
import java.util.Objects;

/**
 * Thresholds used when comparing a slow query report against a baseline.
 * A statement is a regression when it reaches all three thresholds ({@code >=}).
 *
 * @param regressionRatio         minimum {@code currentMean / baselineMean} ratio
 * @param regressionMinExecutions minimum executions required on both sides
 * @param regressionMinTotalTime  minimum total time required in the current period
 */
public record SlowQueryComparisonOptions(double regressionRatio, long regressionMinExecutions,
		Duration regressionMinTotalTime) {

	/** Default mean time ratio threshold (1.5x). */
	public static final double DEFAULT_REGRESSION_RATIO = 1.5;
	/** Default minimum executions required on both baseline and current. */
	public static final long DEFAULT_REGRESSION_MIN_EXECUTIONS = 10L;
	/** Default minimum current total time (1 second). */
	public static final Duration DEFAULT_REGRESSION_MIN_TOTAL_TIME = Duration.ofSeconds(1);

	public SlowQueryComparisonOptions {
		if (Double.isNaN(regressionRatio) || Double.isInfinite(regressionRatio) || regressionRatio <= 0.0) {
			throw new IllegalArgumentException("regressionRatio must be finite and positive: " + regressionRatio);
		}
		if (regressionMinExecutions < 1) {
			throw new IllegalArgumentException(
					"regressionMinExecutions must be at least 1: " + regressionMinExecutions);
		}
		Objects.requireNonNull(regressionMinTotalTime, "regressionMinTotalTime");
		if (regressionMinTotalTime.isNegative()) {
			throw new IllegalArgumentException(
					"regressionMinTotalTime must not be negative: " + regressionMinTotalTime);
		}
	}

	/**
	 * @return default comparison thresholds
	 */
	public static SlowQueryComparisonOptions defaults() {
		return new SlowQueryComparisonOptions(DEFAULT_REGRESSION_RATIO, DEFAULT_REGRESSION_MIN_EXECUTIONS,
				DEFAULT_REGRESSION_MIN_TOTAL_TIME);
	}

	/**
	 * @return minimum current total time in milliseconds
	 */
	public double regressionMinTotalTimeMs() {
		return regressionMinTotalTime.toNanos() / 1_000_000.0;
	}
}
