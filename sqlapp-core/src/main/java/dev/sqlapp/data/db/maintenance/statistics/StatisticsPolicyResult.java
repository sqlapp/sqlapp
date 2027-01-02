package dev.sqlapp.data.db.maintenance.statistics;

import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * The plan of one statistics policy.
 *
 * @param policy the policy
 * @param status the outcome
 * @param tables the tables the policy covers, in name order
 * @param items  the decisions, one for each statistics object
 * @param issues problems and notes
 */
public record StatisticsPolicyResult(StatisticsPolicy policy, Status status, List<TableIdentity> tables,
		List<StatisticsPlanItem> items, List<StatisticsPlanIssue> issues) {

	public StatisticsPolicyResult {
		Objects.requireNonNull(policy, "policy");
		Objects.requireNonNull(status, "status");
		tables = List.copyOf(tables);
		items = List.copyOf(items);
		issues = List.copyOf(issues);
	}

	/** Outcome of planning a policy. */
	public enum Status {
		/** Some statistics are updated. */
		CHANGES(false),
		/** Nothing to do. */
		NO_CHANGE(false),
		/** The database cannot maintain statistics. */
		UNSUPPORTED(true),
		/** The policy, its tables or the measurement are invalid. */
		VALIDATION_FAILED(true);

		private final boolean problem;

		Status(boolean problem) {
			this.problem = problem;
		}

		/** @return whether the plan task fails on it */
		public boolean isProblem() {
			return problem;
		}
	}
}
