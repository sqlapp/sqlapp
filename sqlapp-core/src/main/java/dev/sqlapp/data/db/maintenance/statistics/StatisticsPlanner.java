package dev.sqlapp.data.db.maintenance.statistics;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.sqlapp.data.db.maintenance.MaintenanceTables;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem.Action;

/**
 * Decides, without database access, which statistics are stale. Statistics are
 * updated when
 * <ul>
 * <li>they were never updated and the table has rows or may have rows,</li>
 * <li>{@code modifications >= max(minModifications, rows * modificationRatio)},
 * or the number of modifications is not known, or</li>
 * <li>{@code maxAge} is set and the last update is at least that long ago.</li>
 * </ul>
 */
public final class StatisticsPlanner {

	private StatisticsPlanner() {
	}

	/**
	 * The tables each policy covers.
	 *
	 * @param issues receives the issues of each policy by ID
	 */
	static Map<String, List<TableIdentity>> select(List<StatisticsPolicy> policies, List<TableIdentity> tables,
			Map<String, List<StatisticsPlanIssue>> issues) {
		return MaintenanceTables.select("statistics",
				policies.stream().map(p -> new MaintenanceTables.Target(p.id(), p.tables(), p.excludeTables())).toList(),
				tables, (id, problem) -> {
					List<StatisticsPlanIssue> list = issues.computeIfAbsent(id, k -> new ArrayList<>());
					if (problem != null) {
						StatisticsPlanIssue.Code code = StatisticsPlanIssue.Code.valueOf(problem.code().name());
						list.add(problem.code().isWarning() ? StatisticsPlanIssue.warning(code, problem.message())
								: StatisticsPlanIssue.error(code, problem.message()));
					}
				});
	}

	/** Plans one policy from the measurements of its tables. */
	public static StatisticsPolicyResult plan(StatisticsPolicy policy, List<TableIdentity> tables,
			List<StatisticsMeasurement> measurements, List<StatisticsPlanIssue> issues) {
		List<StatisticsPlanIssue> all = new ArrayList<>(issues);
		List<StatisticsPlanItem> items = new ArrayList<>();
		for (StatisticsMeasurement measurement : measurements) {
			StatisticsPlanItem item = decide(policy, measurement);
			if (item.action() == Action.INVALID) {
				all.add(StatisticsPlanIssue.error(StatisticsPlanIssue.Code.NOT_MEASURED,
						measurement.key() + ": " + item.rule()));
			}
			items.add(item);
		}
		StatisticsPolicyResult.Status status = all.stream()
				.anyMatch(i -> i.severity() == StatisticsPlanIssue.Severity.ERROR)
						? StatisticsPolicyResult.Status.VALIDATION_FAILED
						: items.stream().anyMatch(i -> i.action() == Action.UPDATE)
								? StatisticsPolicyResult.Status.CHANGES
								: StatisticsPolicyResult.Status.NO_CHANGE;
		return new StatisticsPolicyResult(policy, status, tables, items, all);
	}

	/** A policy the database cannot plan. */
	public static StatisticsPolicyResult unsupported(StatisticsPolicy policy, String reason) {
		return new StatisticsPolicyResult(policy, StatisticsPolicyResult.Status.UNSUPPORTED, List.of(), List.of(),
				List.of(StatisticsPlanIssue.error(StatisticsPlanIssue.Code.UNSUPPORTED, reason)));
	}

	/** Decides for one statistics object. */
	public static StatisticsPlanItem decide(StatisticsPolicy policy, StatisticsMeasurement m) {
		if (m.exclusion() != null) {
			return new StatisticsPlanItem(m, Action.EXCLUDED, m.exclusion());
		}
		if (m.problem() != null) {
			return new StatisticsPlanItem(m, Action.INVALID, m.problem());
		}
		if (m.lastUpdated() == null) {
			if (m.tableRows() < 0) {
				return new StatisticsPlanItem(m, Action.UPDATE, "never updated, and the number of rows is not known");
			}
			return m.tableRows() > 0
					? new StatisticsPlanItem(m, Action.UPDATE, "never updated, and the table has " + m.tableRows() + " rows")
					: new StatisticsPlanItem(m, Action.NONE, "never updated, and the table is empty");
		}
		long rows = m.rows() == null ? 0 : m.rows();
		long modifications = m.modifications() == null ? 0 : m.modifications();
		if (modifications < 0) {
			return new StatisticsPlanItem(m, Action.UPDATE,
					"the number of modifications is not known, as after the rows of the table were replaced");
		}
		double threshold = Math.max(policy.minModifications(), rows * policy.modificationRatio());
		String limit = String.format(Locale.ROOT, "%.0f", Math.ceil(threshold)) + " (minModifications "
				+ policy.minModifications() + ", modificationRatio " + policy.modificationRatio() + " of " + rows
				+ " rows)";
		if (modifications >= threshold) {
			return new StatisticsPlanItem(m, Action.UPDATE, "modifications " + modifications + " >= " + limit);
		}
		Duration maxAge = policy.maxAge();
		if (maxAge != null && m.age() != null && m.age().compareTo(maxAge) >= 0) {
			return new StatisticsPlanItem(m, Action.UPDATE, "age " + m.age() + " >= maxAge " + maxAge);
		}
		return new StatisticsPlanItem(m, Action.NONE, "modifications " + modifications + " < " + limit);
	}
}
