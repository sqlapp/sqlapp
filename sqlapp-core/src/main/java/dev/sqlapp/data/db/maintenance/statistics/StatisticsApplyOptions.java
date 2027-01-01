package dev.sqlapp.data.db.maintenance.statistics;

import java.time.Duration;
import java.time.Instant;

/**
 * Options of a statistics apply.
 *
 * @param runId       identifier of the run, or {@code null} for a new one
 * @param lockTimeout longest wait for one lock
 * @param deadline    no update starts after it; {@code null} for none
 * @param approved    the approved plan, or {@code null}
 */
public record StatisticsApplyOptions(String runId, Duration lockTimeout, Instant deadline,
		StatisticsApprovedPlan approved) {

	/** Default {@code lockTimeout}. */
	public static final Duration DEFAULT_LOCK_TIMEOUT = Duration.ofSeconds(3);

	public StatisticsApplyOptions {
		lockTimeout = lockTimeout == null ? DEFAULT_LOCK_TIMEOUT : lockTimeout;
	}
}
