package dev.sqlapp.data.db.maintenance.statistics;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;

/**
 * An approved statistics plan: an allow-list of updates. The apply measures
 * again; stale statistics that are not in the plan are {@code NOT_APPROVED}.
 *
 * @param database the database the plan is for
 * @param policies approved updates by policy ID
 */
public record StatisticsApprovedPlan(DatabaseIdentity database, Map<String, Policy> policies) {

	public StatisticsApprovedPlan {
		Objects.requireNonNull(database, "database");
		policies = Map.copyOf(policies);
	}

	/**
	 * The approved updates of a policy.
	 *
	 * @param sample how many rows the updates read
	 * @param keys   {@link StatisticsMeasurement#key()} of the statistics
	 */
	public record Policy(String sample, Set<String> keys) {
		public Policy {
			keys = Set.copyOf(keys);
		}
	}

	/** @return why nothing of the policy is approved, or {@code null} */
	public String policyDrift(StatisticsPolicy policy) {
		Policy approved = policies.get(policy.id());
		if (approved == null) {
			return "the policy is not in the approved plan";
		}
		return policy.sample().toString().equals(approved.sample()) ? null
				: "DRIFTED: sample " + policy.sample() + " is not the approved " + approved.sample();
	}

	/** @return why the update is not approved, or {@code null} */
	public String drift(StatisticsPolicy policy, StatisticsMeasurement measurement) {
		return policies.get(policy.id()).keys().contains(measurement.key()) ? null
				: "DRIFTED: the update of " + measurement.key() + " is not in the approved plan";
	}
}
