package dev.sqlapp.data.db.maintenance.index;

import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;

/**
 * An approved index plan: an allow-list of operations. The apply measures
 * again; an index partition whose live operation is the approved one or a
 * lighter one is applied, and a heavier one, or one not in the plan, is
 * {@code NOT_APPROVED}.
 *
 * @param database   the database the plan is for
 * @param operations approved action by policy ID, then by
 *                   {@link IndexMeasurement#key()}
 */
public record IndexApprovedPlan(DatabaseIdentity database,
		Map<String, Map<String, IndexPlanItem.Action>> operations) {

	public IndexApprovedPlan {
		Objects.requireNonNull(database, "database");
		operations = Map.copyOf(operations);
	}

	/**
	 * @return why the live action is not approved, or {@code null}
	 */
	public String drift(String policyId, IndexMeasurement measurement, IndexPlanItem.Action live) {
		Map<String, IndexPlanItem.Action> policy = operations.get(policyId);
		if (policy == null) {
			return "the policy is not in the approved plan";
		}
		IndexPlanItem.Action approved = policy.get(measurement.key());
		if (approved == null) {
			return live.weight() == 0 ? null : "DRIFTED: " + measurement.key() + " is not in the approved plan";
		}
		if (live.weight() > approved.weight()) {
			return "DRIFTED: " + live + " is heavier than the approved " + approved;
		}
		return null;
	}
}
