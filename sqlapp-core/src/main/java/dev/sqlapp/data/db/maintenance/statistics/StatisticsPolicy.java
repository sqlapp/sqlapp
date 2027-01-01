package dev.sqlapp.data.db.maintenance.statistics;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * A policy of the {@code statistics} section: which statistics are stale and
 * how they are updated.
 *
 * @param id                the policy ID
 * @param tables            {@code table} or {@code schema.table}; empty for
 *                          every user table
 * @param excludeTables     names to leave out, with {@code *} as a wildcard
 * @param minModifications  fewer modified rows never make statistics stale
 * @param modificationRatio modified rows, as a part of the rows at the last
 *                          update, from which statistics are stale
 * @param maxAge            age from which statistics are updated whatever was
 *                          modified, or {@code null}
 * @param sample            how many rows are read
 * @param statementTimeout  longest time of one statement
 */
public record StatisticsPolicy(String id, List<String> tables, List<String> excludeTables, long minModifications,
		double modificationRatio, Duration maxAge, Sample sample, Duration statementTimeout) {

	public static final long DEFAULT_MIN_MODIFICATIONS = 1000;

	public static final double DEFAULT_MODIFICATION_RATIO = 0.10;

	public static final Duration DEFAULT_STATEMENT_TIMEOUT = Duration.ofHours(1);

	public StatisticsPolicy {
		Objects.requireNonNull(id, "id");
		tables = tables == null ? List.of() : List.copyOf(tables);
		excludeTables = excludeTables == null ? List.of() : List.copyOf(excludeTables);
		if (minModifications < 1) {
			throw new IllegalArgumentException("minModifications: must be 1 or more");
		}
		if (!(modificationRatio >= 0 && modificationRatio <= 1)) {
			throw new IllegalArgumentException("modificationRatio: must be from 0 to 1, such as 0.10 for 10%");
		}
		if (maxAge != null && (maxAge.isNegative() || maxAge.isZero())) {
			throw new IllegalArgumentException("maxAge: must be positive");
		}
		sample = sample == null ? Sample.DEFAULT : sample;
		statementTimeout = statementTimeout == null ? DEFAULT_STATEMENT_TIMEOUT : statementTimeout;
		if (statementTimeout.compareTo(Duration.ofSeconds(1)) < 0
				|| statementTimeout.compareTo(Duration.ofDays(1)) > 0) {
			throw new IllegalArgumentException("statementTimeout: must be from PT1S to P1D");
		}
	}

	/** A policy for every user table with the default settings. */
	public StatisticsPolicy(String id) {
		this(id, List.of(), List.of(), DEFAULT_MIN_MODIFICATIONS, DEFAULT_MODIFICATION_RATIO, null, null, null);
	}

	/** Where the number of rows to read comes from. */
	public enum SampleMode {
		/** No option: the default of the server, including a persisted percentage. */
		DEFAULT,
		/** Every row. */
		FULLSCAN,
		/** The rate of the last update. */
		RESAMPLE,
		/** A percentage of the rows. */
		PERCENT
	}

	/**
	 * How many rows an update reads.
	 *
	 * @param mode    the mode
	 * @param percent 1 to 100 for {@code PERCENT}, otherwise {@code null}
	 */
	public record Sample(SampleMode mode, Integer percent) {

		public static final Sample DEFAULT = new Sample(SampleMode.DEFAULT, null);

		public static final Sample FULLSCAN = new Sample(SampleMode.FULLSCAN, null);

		public static final Sample RESAMPLE = new Sample(SampleMode.RESAMPLE, null);

		public Sample {
			Objects.requireNonNull(mode, "mode");
			if (mode == SampleMode.PERCENT ? percent == null || percent < 1 || percent > 100 : percent != null) {
				throw new IllegalArgumentException("sample: a percentage from 1 to 100 is required");
			}
		}

		public static Sample percent(int percent) {
			return new Sample(SampleMode.PERCENT, percent);
		}

		/** @return the value in the policy file, such as {@code FULLSCAN} or {@code 20} */
		@Override
		public String toString() {
			return mode == SampleMode.PERCENT ? percent.toString() : mode.name();
		}
	}
}
