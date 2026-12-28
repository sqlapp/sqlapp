package dev.sqlapp.data.db.maintenance.index;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.MaintenanceRun;

/**
 * The result of an index apply.
 *
 * @param run          the run
 * @param results      results in the order they happened
 * @param recordFailed whether a record could not be written
 */
public record IndexApplyResult(MaintenanceRun run, List<IndexItemResult> results, boolean recordFailed) {

	public IndexApplyResult {
		Objects.requireNonNull(run, "run");
		results = List.copyOf(results);
	}

	/**
	 * @return {@code true} when no result is a failure and every record was written
	 */
	public boolean isSuccessful() {
		return !recordFailed && results.stream().noneMatch(r -> r.status().isFailure());
	}

	/** @return the number of results by status */
	public Map<IndexItemResult.Status, Integer> summary() {
		Map<IndexItemResult.Status, Integer> map = new EnumMap<>(IndexItemResult.Status.class);
		for (IndexItemResult.Status status : IndexItemResult.Status.values()) {
			map.put(status, 0);
		}
		results.forEach(r -> map.merge(r.status(), 1, Integer::sum));
		return map;
	}
}
