package dev.sqlapp.data.db.maintenance.purge;

import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;

/**
 * The parts of an approved row purge plan the apply checks. Approval fixes the
 * predicate and the limits, not the rows: the apply deletes with the approved
 * cutoff when it is not later than the live one, and fails otherwise.
 *
 * @param database identity of the database the plan was made for
 * @param policies approved policies by ID
 */
public record RowPurgeApprovedPlan(DatabaseIdentity database, Map<String, Entry> policies) {

	/**
	 * One approved policy.
	 *
	 * @param planId            identity of the plan
	 * @param tableId           identifier of the table
	 * @param tableUid          string identifier of the table, or {@code null}
	 * @param policyFingerprint identity of the policy
	 * @param stateFingerprint  identity of the database state
	 * @param action            approved action, or {@code null}
	 * @param cutoff            approved cutoff
	 */
	public record Entry(String planId, long tableId, String tableUid, String policyFingerprint, String stateFingerprint,
			RowPurgeAction action, RowPurgeCutoff cutoff) {
	}

	public RowPurgeApprovedPlan {
		Objects.requireNonNull(database, "database");
		policies = Map.copyOf(policies);
	}
}
