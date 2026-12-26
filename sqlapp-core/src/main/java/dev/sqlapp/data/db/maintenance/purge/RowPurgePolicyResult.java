package dev.sqlapp.data.db.maintenance.purge;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * The plan of one row purge policy against a database: the schema plan, the
 * table found, the row estimate, the batch SQL and the fingerprints an approval
 * is checked with.
 *
 * @param policy            the policy
 * @param plan              the schema plan, or {@code null} when the dialect
 *                          does not support row purge
 * @param status            status of the policy
 * @param table             the table in the database, or {@code null}
 * @param estimate          rows that would be deleted
 * @param sqlTemplate       the batch {@code DELETE}, or {@code null} when it
 *                          cannot run
 * @param executionSettings connection settings the strategy depends on
 * @param policyFingerprint identity of the policy with its defaults resolved
 * @param stateFingerprint  identity of the observed database state
 * @param planId            identity of this plan
 * @param issues            every issue, of the schema plan and of the database
 */
public record RowPurgePolicyResult(RowPurgePolicy policy, RowPurgePlan plan, Status status, TableIdentity table,
		Estimate estimate, String sqlTemplate, Map<String, String> executionSettings, String policyFingerprint,
		String stateFingerprint, String planId, List<RowPurgePlanIssue> issues) {

	/** Status of a planned policy. */
	public enum Status {
		/** {@code action: DELETE} and no rows to delete, when counted. */
		NO_CHANGE,
		/** {@code action: DELETE} and rows to delete, or not counted. */
		CHANGES,
		/** No {@code action}: planned and reported only. */
		REPORT_ONLY,
		/** The database, table kind, column type or an option is not supported. */
		UNSUPPORTED,
		/** The policy or the table failed a safety check. */
		VALIDATION_FAILED;

		/**
		 * @return {@code true} for {@link #UNSUPPORTED} and {@link #VALIDATION_FAILED}
		 */
		public boolean isProblem() {
			return this == UNSUPPORTED || this == VALIDATION_FAILED;
		}
	}

	/**
	 * Rows that would be deleted.
	 *
	 * @param countMode     how they were counted
	 * @param estimatedRows rows counted, at most {@code maxRowsPerRun} when
	 *                      bounded, or {@code null} when not counted
	 * @param moreRowsExist whether more than {@code maxRowsPerRun} rows match, or
	 *                      {@code null} when not known
	 */
	public record Estimate(CountMode countMode, Long estimatedRows, Boolean moreRowsExist) {

		public static final Estimate NONE = new Estimate(CountMode.NONE, null, null);

		public Estimate {
			Objects.requireNonNull(countMode, "countMode");
		}
	}

	public RowPurgePolicyResult {
		Objects.requireNonNull(policy, "policy");
		Objects.requireNonNull(status, "status");
		estimate = estimate == null ? Estimate.NONE : estimate;
		executionSettings = executionSettings == null ? Map.of() : Map.copyOf(executionSettings);
		issues = List.copyOf(issues);
	}

	/** @return the planned target, or {@code null} */
	public RowPurgePlan.Target target() {
		return plan == null ? null : plan.target();
	}

	/** @return the cutoff of the plan, or {@code null} */
	public RowPurgeCutoff cutoff() {
		return plan == null ? null : plan.cutoff();
	}

	/** @return {@code true} when an issue is an error */
	public boolean hasErrors() {
		return issues.stream().anyMatch(RowPurgePlanIssue::isError);
	}
}
