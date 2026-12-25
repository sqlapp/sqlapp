package dev.sqlapp.data.db.maintenance.index;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;

/**
 * Options of an index apply.
 *
 * @param runId              identifier of the run, or {@code null} for a new
 *                           one
 * @param lockTimeout        longest wait for one lock
 * @param deadline           no operation starts after it, and a resumable
 *                           rebuild pauses at it; {@code null} for none
 * @param allowOffline       {@code INDEX_REBUILD_OFFLINE} is allowed
 * @param approved           the approved plan, or {@code null}
 * @param ownPausedRebuilds  paused resumable rebuilds that sqlapp started, as
 *                           {@link #pausedKey}; others are left alone
 */
public record IndexApplyOptions(String runId, Duration lockTimeout, Instant deadline, boolean allowOffline,
		IndexApprovedPlan approved, Set<String> ownPausedRebuilds) {

	/** Default {@code lockTimeout}. */
	public static final Duration DEFAULT_LOCK_TIMEOUT = Duration.ofSeconds(3);

	public IndexApplyOptions {
		lockTimeout = lockTimeout == null ? DEFAULT_LOCK_TIMEOUT : lockTimeout;
		ownPausedRebuilds = ownPausedRebuilds == null ? Set.of() : Set.copyOf(ownPausedRebuilds);
	}

	/**
	 * @return the key of a paused rebuild in records: table ID, index ID and
	 *         start time
	 */
	public static String pausedKey(long tableId, int indexId, Instant startTime) {
		return tableId + ":" + indexId + ":" + startTime;
	}
}
