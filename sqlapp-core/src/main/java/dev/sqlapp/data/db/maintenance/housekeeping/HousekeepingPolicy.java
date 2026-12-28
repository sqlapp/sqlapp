package dev.sqlapp.data.db.maintenance.housekeeping;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Objects;

/**
 * Policy for local maintenance housekeeping ({@code housekeeping} section of
 * {@code maintenance.yaml}).
 */
public record HousekeepingPolicy(RunRecords runRecords) {

	/** Default number of latest run directories always retained. */
	public static final int DEFAULT_KEEP_LATEST = 10;

	public HousekeepingPolicy {
		Objects.requireNonNull(runRecords, "runRecords");
	}

	/**
	 * Retention settings for local run directories under {@code runDirectory}.
	 */
	public record RunRecords(Keep keep, int keepLatest) {

		public RunRecords {
			Objects.requireNonNull(keep, "keep");
			if (keepLatest < 0) {
				throw new IllegalArgumentException("keepLatest must be 0 or greater: " + keepLatest);
			}
		}
	}

	/**
	 * Minimum age before a run directory may be deleted: positive {@code days} or
	 * {@code months}.
	 */
	public record Keep(int count, Unit unit) {

		public enum Unit {
			DAYS, MONTHS
		}

		public Keep {
			Objects.requireNonNull(unit, "unit");
			if (count < 1) {
				throw new IllegalArgumentException("keep count must be 1 or greater: " + count);
			}
		}

		/**
		 * @param baseTime reference time in UTC
		 * @return runs started before this instant are older than {@code keep}
		 */
		public Instant cutoff(Instant baseTime) {
			ZonedDateTime utc = baseTime.atZone(ZoneOffset.UTC);
			return switch (unit) {
			case DAYS -> utc.minusDays(count).toInstant();
			case MONTHS -> utc.minusMonths(count).toInstant();
			};
		}
	}
}
