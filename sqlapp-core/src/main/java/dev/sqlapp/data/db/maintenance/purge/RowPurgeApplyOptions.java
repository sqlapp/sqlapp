package dev.sqlapp.data.db.maintenance.purge;

import java.time.Duration;
import java.util.Objects;

/**
 * Settings of a row purge apply.
 *
 * @param runId            identifier to give the run, such as the one of the
 *                         partitions of the same apply, or {@code null} for a
 *                         new one
 * @param lockTimeout      longest wait for one lock of a batch
 * @param statementTimeout longest time of one batch statement
 * @param maxClockSkew     largest difference of the clocks of the database and
 *                         the apply for a delete to run
 * @param allowDelete      whether {@link RowPurgeAction#DELETE} is allowed
 * @param approved         approved plan to apply against, or {@code null}
 */
public record RowPurgeApplyOptions(String runId, Duration lockTimeout, Duration statementTimeout,
		Duration maxClockSkew, boolean allowDelete, RowPurgeApprovedPlan approved) {

	public static final Duration DEFAULT_LOCK_TIMEOUT = Duration.ofSeconds(3);

	public static final Duration DEFAULT_STATEMENT_TIMEOUT = Duration.ofSeconds(30);

	public static final Duration DEFAULT_MAX_CLOCK_SKEW = Duration.ofMinutes(5);

	private static final Duration MAX_TIMEOUT = Duration.ofDays(1);

	public RowPurgeApplyOptions {
		lockTimeout = timeout(lockTimeout == null ? DEFAULT_LOCK_TIMEOUT : lockTimeout, "lockTimeout");
		statementTimeout = timeout(statementTimeout == null ? DEFAULT_STATEMENT_TIMEOUT : statementTimeout,
				"statementTimeout");
		maxClockSkew = maxClockSkew == null ? DEFAULT_MAX_CLOCK_SKEW : maxClockSkew;
		if (maxClockSkew.isNegative() || maxClockSkew.isZero()) {
			throw new IllegalArgumentException("maxClockSkew: must be positive; it cannot be turned off");
		}
	}

	private static Duration timeout(Duration value, String name) {
		Objects.requireNonNull(value, name);
		if (value.compareTo(Duration.ofMillis(1)) < 0 || value.compareTo(MAX_TIMEOUT) > 0) {
			throw new IllegalArgumentException(name + ": must be from 1 millisecond to one day: " + value);
		}
		return value;
	}
}
