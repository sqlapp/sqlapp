package dev.sqlapp.data.db.maintenance.statistics;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.MaintenanceRun;

/**
 * The result of a statistics apply.
 *
 * @param run          the run
 * @param results      results in policy and table order
 * @param recordFailed whether a record could not be written
 */
public record StatisticsApplyResult(MaintenanceRun run, List<StatisticsItemResult> results, boolean recordFailed) {

	public StatisticsApplyResult {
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
	public Map<StatisticsItemResult.Status, Integer> summary() {
		Map<StatisticsItemResult.Status, Integer> map = new EnumMap<>(StatisticsItemResult.Status.class);
		for (StatisticsItemResult.Status status : StatisticsItemResult.Status.values()) {
			map.put(status, 0);
		}
		results.forEach(r -> map.merge(r.status(), 1, Integer::sum));
		return map;
	}
}
