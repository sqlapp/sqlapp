package dev.sqlapp.data.db.maintenance.housekeeping;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Result of planning local run-record housekeeping.
 */
public record HousekeepingPlanResult(Instant baseTime, Instant cutoff, List<Entry> entries, List<String> problems) {

	public enum Action {
		DELETE, KEEP
	}

	public enum KeepReason {
		NEWER_THAN_KEEP, KEEP_LATEST, INCOMPLETE_RUN, UNREADABLE_RECORD, PAUSED_INDEX_REBUILD, ACTIVE_DETACHED_TABLE
	}

	public record Entry(String directoryName, Instant startedAt, Action action, KeepReason keepReason) {

		public Entry {
			Objects.requireNonNull(directoryName, "directoryName");
			Objects.requireNonNull(action, "action");
		}
	}

	public HousekeepingPlanResult {
		Objects.requireNonNull(baseTime, "baseTime");
		Objects.requireNonNull(cutoff, "cutoff");
		entries = List.copyOf(entries);
		problems = List.copyOf(problems);
	}

	public List<Entry> toDelete() {
		return entries.stream().filter(e -> e.action() == Action.DELETE).toList();
	}

	public List<Entry> toKeep() {
		return entries.stream().filter(e -> e.action() == Action.KEEP).toList();
	}
}
