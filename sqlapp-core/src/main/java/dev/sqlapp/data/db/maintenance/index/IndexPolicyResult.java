package dev.sqlapp.data.db.maintenance.index;

import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * The plan of one index policy.
 *
 * @param policy the policy
 * @param status the outcome
 * @param tables the tables the policy covers, in name order
 * @param items  the decisions, one for each measured index partition
 * @param issues problems and notes
 */
public record IndexPolicyResult(IndexPolicy policy, Status status, List<TableIdentity> tables,
		List<IndexPlanItem> items, List<IndexPlanIssue> issues) {

	public IndexPolicyResult {
		Objects.requireNonNull(policy, "policy");
		Objects.requireNonNull(status, "status");
		tables = List.copyOf(tables);
		items = List.copyOf(items);
		issues = List.copyOf(issues);
	}

	/** Outcome of planning a policy. */
	public enum Status {
		/** Some index partitions are reorganized or rebuilt. */
		CHANGES(false),
		/** Nothing to do. */
		NO_CHANGE(false),
		/** The database cannot maintain indexes. */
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

	/** @return the items that change an index */
	public List<IndexPlanItem> changes() {
		return items.stream().filter(IndexPlanItem::changes).toList();
	}
}
