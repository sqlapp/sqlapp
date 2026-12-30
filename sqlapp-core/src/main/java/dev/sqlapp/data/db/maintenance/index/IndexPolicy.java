package dev.sqlapp.data.db.maintenance.index;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * A policy of index maintenance: which tables, and when an index is reorganized
 * or rebuilt. REBUILD explicitly rebuilds eligible units without thresholds.
 * With the default FRAGMENTATION strategy, thresholds are half-open percentages of fragmentation: below
 * {@code reorganizeFrom} nothing is done, from {@code reorganizeFrom} up to
 * (not including) {@code rebuildFrom} the index is reorganized, and from
 * {@code rebuildFrom} it is rebuilt.
 *
 * @param id               unique in the policy file
 * @param tables           {@code schema.table} or {@code table} names; empty
 *                         for every user table
 * @param excludeTables    names or {@code *} patterns to leave out
 * @param minPageCount     an index partition with fewer pages is never
 *                         maintained
 * @param reorganizeFrom   percent from which an index is reorganized
 * @param rebuildFrom      percent from which an index is rebuilt
 * @param scanMode         the mode of {@code dm_db_index_physical_stats}
 * @param rebuild          how a rebuild runs
 * @param strategy         FRAGMENTATION (default) or explicit REBUILD without thresholds
 * @param statementTimeout longest time of one operation
 */
public record IndexPolicy(String id, List<String> tables, List<String> excludeTables, long minPageCount,
		double reorganizeFrom, double rebuildFrom, ScanMode scanMode, Rebuild rebuild, Duration statementTimeout, Strategy strategy) {

	/** Default {@code minPageCount}. */
	public static final long DEFAULT_MIN_PAGE_COUNT = 1000;
	/** Default {@code reorganizeFrom}. */
	public static final double DEFAULT_REORGANIZE_FROM = 10;
	/** Default {@code rebuildFrom}. */
	public static final double DEFAULT_REBUILD_FROM = 30;
	/** Default {@code statementTimeout}. */
	public static final Duration DEFAULT_STATEMENT_TIMEOUT = Duration.ofHours(2);

	public IndexPolicy {
		if (id == null || id.isBlank()) {
			throw new IllegalArgumentException("id: a non-blank value is required");
		}
		tables = tables == null ? List.of() : List.copyOf(tables);
		excludeTables = excludeTables == null ? List.of() : List.copyOf(excludeTables);
		if (minPageCount < 0) {
			throw new IllegalArgumentException("minPageCount: must not be negative");
		}
		if (!(reorganizeFrom >= 0 && reorganizeFrom <= 100)) {
			throw new IllegalArgumentException("reorganizeFrom: must be from 0 to 100");
		}
		if (!(rebuildFrom >= 0 && rebuildFrom <= 100)) {
			throw new IllegalArgumentException("rebuildFrom: must be from 0 to 100");
		}
		if (reorganizeFrom > rebuildFrom) {
			throw new IllegalArgumentException("reorganizeFrom: must not be greater than rebuildFrom");
		}
		scanMode = scanMode == null ? ScanMode.LIMITED : scanMode;
		rebuild = rebuild == null ? Rebuild.DEFAULT : rebuild;
		strategy = strategy == null ? Strategy.FRAGMENTATION : strategy;
		if (strategy == Strategy.REBUILD) {
			if (tables.isEmpty()) {
				throw new IllegalArgumentException("tables: explicit table names are required for strategy REBUILD");
			}
			if (minPageCount != DEFAULT_MIN_PAGE_COUNT || reorganizeFrom != DEFAULT_REORGANIZE_FROM
					|| rebuildFrom != DEFAULT_REBUILD_FROM || scanMode != ScanMode.LIMITED) {
				throw new IllegalArgumentException("strategy: REBUILD cannot use measurement thresholds or scanMode");
			}
		}
		statementTimeout = statementTimeout == null ? DEFAULT_STATEMENT_TIMEOUT : statementTimeout;
		if (statementTimeout.compareTo(Duration.ofSeconds(1)) < 0
				|| statementTimeout.compareTo(Duration.ofDays(1)) > 0) {
			throw new IllegalArgumentException("statementTimeout: must be from PT1S to P1D");
		}
	}

	/** Threshold-based policy; the original constructor retains its behavior. */
	public IndexPolicy(String id, List<String> tables, List<String> excludeTables, long minPageCount,
			double reorganizeFrom, double rebuildFrom, ScanMode scanMode, Rebuild rebuild, Duration statementTimeout) {
		this(id, tables, excludeTables, minPageCount, reorganizeFrom, rebuildFrom, scanMode, rebuild,
				statementTimeout, Strategy.FRAGMENTATION);
	}

	/** How maintenance is selected. */
	public enum Strategy {
		/** Use the measured fragmentation and page thresholds. */
		FRAGMENTATION,
		/** Rebuild eligible indexes (or the dialect's whole-table unit), regardless of measurements. */
		REBUILD
	}

	/** A named set of tables with the default settings of the chosen strategy. */
	public IndexPolicy(String id, List<String> tables, Strategy strategy) {
		this(id, tables, List.of(), DEFAULT_MIN_PAGE_COUNT, DEFAULT_REORGANIZE_FROM, DEFAULT_REBUILD_FROM,
				null, null, null, strategy);
	}

	/** A policy for every user table with the default settings. */
	public IndexPolicy(String id) {
		this(id, List.of(), List.of(), DEFAULT_MIN_PAGE_COUNT, DEFAULT_REORGANIZE_FROM, DEFAULT_REBUILD_FROM, null,
				null, null);
	}

	/**
	 * @return why the settings cannot be used together, or {@code null}
	 */
	public String invalidCombination() {
		if (rebuild.resumable() == Resumable.REQUIRED && rebuild.sortInTempdb()) {
			return "resumable: REQUIRED cannot be combined with sortInTempdb: true";
		}
		if (rebuild.resumable() == Resumable.REQUIRED && rebuild.online() == Online.OFF) {
			return "resumable: REQUIRED cannot be combined with online: OFF";
		}
		return null;
	}

	/** Mode of {@code sys.dm_db_index_physical_stats}. */
	public enum ScanMode {
		/** Fastest; no page density. */
		LIMITED,
		/** Samples pages; page density is estimated. */
		SAMPLED,
		/** Reads every page. */
		DETAILED
	}

	/** Whether a rebuild runs online. */
	public enum Online {
		/** Never offline; {@code offlineFallback} when online is not possible. */
		REQUIRED,
		/** Offline only when the apply allows {@code INDEX_REBUILD_OFFLINE}. */
		PREFERRED,
		/** Always offline; needs {@code INDEX_REBUILD_OFFLINE}. */
		OFF
	}

	/** What a rebuild that cannot run becomes. */
	public enum OfflineFallback {
		/** {@code REORGANIZE}, when page locks are allowed. */
		REORGANIZE,
		/** Nothing. */
		SKIP
	}

	/** Whether a rebuild is resumable. */
	public enum Resumable {
		/** Resumable when the index allows it. */
		PREFERRED,
		/** Only resumable rebuilds. */
		REQUIRED,
		/** Never resumable. */
		OFF
	}

	/** {@code ABORT_AFTER_WAIT} of {@code WAIT_AT_LOW_PRIORITY}. */
	public enum AbortAfterWait {
		NONE, SELF, BLOCKERS
	}

	/**
	 * {@code WAIT_AT_LOW_PRIORITY} of an online rebuild.
	 *
	 * @param maxDuration    whole minutes, from 1 minute
	 * @param abortAfterWait what happens after the wait
	 */
	public record LowPriority(Duration maxDuration, AbortAfterWait abortAfterWait) {
		public LowPriority {
			Objects.requireNonNull(maxDuration, "maxDuration");
			if (maxDuration.toMinutes() < 1 || !maxDuration.equals(Duration.ofMinutes(maxDuration.toMinutes()))) {
				throw new IllegalArgumentException(
						"waitAtLowPriority.maxDuration: whole minutes, from PT1M, are required");
			}
			abortAfterWait = abortAfterWait == null ? AbortAfterWait.NONE : abortAfterWait;
		}
	}

	/**
	 * How a rebuild runs. sqlapp never passes {@code FILLFACTOR}, {@code PAD_INDEX}
	 * or {@code DATA_COMPRESSION}: a rebuild keeps the stored settings of the
	 * index.
	 *
	 * @param online            online or offline
	 * @param offlineFallback   what a rebuild that cannot run becomes
	 * @param resumable         resumable or not
	 * @param maxDop            {@code MAXDOP}, or {@code null} for the server
	 *                          setting
	 * @param sortInTempdb      {@code SORT_IN_TEMPDB = ON}
	 * @param waitAtLowPriority {@code WAIT_AT_LOW_PRIORITY}, or {@code null}
	 */
	public record Rebuild(Online online, OfflineFallback offlineFallback, Resumable resumable, Integer maxDop,
			boolean sortInTempdb, LowPriority waitAtLowPriority) {

		/** The default settings. */
		public static final Rebuild DEFAULT = new Rebuild(null, null, null, null, false, null);

		public Rebuild {
			online = online == null ? Online.REQUIRED : online;
			offlineFallback = offlineFallback == null ? OfflineFallback.REORGANIZE : offlineFallback;
			resumable = resumable == null ? Resumable.PREFERRED : resumable;
			if (maxDop != null && (maxDop < 0 || maxDop > 64)) {
				throw new IllegalArgumentException("maxDop: must be from 0 to 64");
			}
		}
	}
}
