package dev.sqlapp.data.db.maintenance.statistics;

import java.util.Objects;

/**
 * The decision for one statistics object.
 *
 * @param measurement the state it was decided from
 * @param action      what to do
 * @param rule        the rule that matched, or the reason
 */
public record StatisticsPlanItem(StatisticsMeasurement measurement, Action action, String rule) {

	public StatisticsPlanItem {
		Objects.requireNonNull(measurement, "measurement");
		Objects.requireNonNull(action, "action");
	}

	/** What to do with the statistics. */
	public enum Action {
		/** Not stale. */
		NONE,
		/** Stale. */
		UPDATE,
		/** Never maintained; see the rule. */
		EXCLUDED,
		/** Not measured, such as without permission. */
		INVALID
	}
}
