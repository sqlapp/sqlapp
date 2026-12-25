package dev.sqlapp.data.db.maintenance.purge;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.MaintenanceRun;

/**
 * The result of a row purge apply.
 *
 * @param run             the run
 * @param results         one result for each policy, in order
 * @param connectionState state of the connection at the end
 * @param recordFailed    whether the end of the run could not be recorded
 */
public record RowPurgeApplyResult(MaintenanceRun run, List<RowPurgeTableResult> results,
		ConnectionState connectionState, boolean recordFailed) {

	/** State of the connection the apply used. */
	public enum ConnectionState {
		/** Usable; the caller closes it. */
		OPEN,
		/** Aborted and closed by the apply. */
		DISCARDED_AND_CLOSED,
		/**
		 * The apply could not show that it is closed; it is left as it is, because
		 * closing it could commit an open transaction with some drivers.
		 */
		DISCARDED
	}

	public RowPurgeApplyResult {
		Objects.requireNonNull(run, "run");
		results = List.copyOf(results);
		Objects.requireNonNull(connectionState, "connectionState");
	}

	/**
	 * @return {@code true} when no result is a failure and every record was written
	 */
	public boolean isSuccessful() {
		return !recordFailed && results.stream().noneMatch(r -> r.status().isFailure() || r.recordFailed());
	}

	/** @return the number of results by status */
	public Map<RowPurgeTableResult.Status, Integer> summary() {
		Map<RowPurgeTableResult.Status, Integer> map = new EnumMap<>(RowPurgeTableResult.Status.class);
		for (RowPurgeTableResult.Status status : RowPurgeTableResult.Status.values()) {
			map.put(status, 0);
		}
		results.forEach(r -> map.merge(r.status(), 1, Integer::sum));
		return map;
	}

	/** @return rows deleted directly in every table */
	public long deletedRows() {
		return results.stream().mapToLong(RowPurgeTableResult::deletedRows).sum();
	}
}
