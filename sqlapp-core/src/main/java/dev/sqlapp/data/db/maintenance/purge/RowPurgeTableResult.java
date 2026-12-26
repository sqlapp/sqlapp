package dev.sqlapp.data.db.maintenance.purge;

import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * The result of one row purge policy in an apply. Row counts are rows the batch
 * {@code DELETE} reported for the target table; cascaded deletes and trigger
 * effects are not in them.
 *
 * @param policyId              policy
 * @param status                result
 * @param plan                  the plan under the run lock, or the first plan
 *                              when the lock was not taken
 * @param table                 the table, or {@code null}
 * @param deletedRows           rows deleted in committed batches
 * @param completedBatches      committed batches
 * @param stopReason            why the batches stopped, or {@code null}
 * @param deferredByLimit       whether a row or time budget stopped them
 * @param remainingRowsMayExist {@code true} unless matching rows were shown to
 *                              be gone; a zero-row batch does not show it
 * @param elapsedMillis         time of the batches
 * @param liveCutoff            cutoff of the plan under the run lock
 * @param approvedCutoff        cutoff of the approved plan, or {@code null}
 * @param effectiveCutoff       cutoff the batches deleted with
 * @param approvedPlanId        plan ID of the approval, or {@code null}
 * @param failureKind           kind of failure, or {@code null}
 * @param sqlState              SQLSTATE of the failure, or {@code null}
 * @param message               why, or {@code null}
 * @param recordFailed          whether the result could not be recorded
 */
public record RowPurgeTableResult(String policyId, Status status, RowPurgePolicyResult plan, TableIdentity table,
		long deletedRows, int completedBatches, StopReason stopReason, boolean deferredByLimit,
		boolean remainingRowsMayExist, long elapsedMillis, RowPurgeCutoff liveCutoff, RowPurgeCutoff approvedCutoff,
		RowPurgeCutoff effectiveCutoff, String approvedPlanId, RowPurgeSupport.FailureKind failureKind, String sqlState,
		String message, boolean recordFailed) {

	/** Result of a policy. */
	public enum Status {
		/** Rows were deleted; see the stop reason. */
		APPLIED(false),
		/** No row was deleted, or the policy is report only. */
		NO_CHANGE(false),
		/** The policy asks for {@code DELETE}, which the apply does not allow. */
		NOT_ALLOWED(false),
		/** The dialect, the table or an option is not supported. */
		UNSUPPORTED(false),
		/**
		 * A precondition failed: a plan issue, the clock, the approved plan, a
		 * permission or a replaced table.
		 */
		NOT_APPLIED(true),
		/** Another run holds the run lock of the table. */
		DEFERRED_CONCURRENT(false),
		/** With {@code skipLocked}, every matching row was locked by others. */
		DEFERRED_LOCKED(false),
		/** Some batches were committed, then one failed and was rolled back. */
		PARTIAL_FAILED(true),
		/** The delete failed before any batch was committed. */
		FAILED(true),
		/** The commit of a batch was sent, but its result is not known. */
		COMMIT_UNCERTAIN(true);

		private final boolean failure;

		Status(boolean failure) {
			this.failure = failure;
		}

		/** @return {@code true} when this result fails the apply */
		public boolean isFailure() {
			return failure;
		}
	}

	/** Why the batches of a table stopped. */
	public enum StopReason {
		/** A batch deleted no row. */
		NO_ROWS_DELETED,
		/** A batch with {@code skipLocked} found no unlocked row. */
		NO_UNLOCKED_ROWS,
		/** {@code maxRowsPerRun} rows were deleted. */
		MAX_ROWS_REACHED,
		/** {@code maxDurationPerTable} was used up. */
		MAX_DURATION_REACHED,
		/** A batch failed. */
		FAILED,
		/** The commit result of a batch is not known. */
		COMMIT_UNCERTAIN
	}

	public RowPurgeTableResult {
		Objects.requireNonNull(policyId, "policyId");
		Objects.requireNonNull(status, "status");
	}

	/** A result of a table on which no batch ran. */
	static RowPurgeTableResult notRun(String policyId, Status status, RowPurgePolicyResult plan, TableIdentity table,
			RowPurgeSupport.FailureKind kind, String sqlState, String message) {
		return new RowPurgeTableResult(policyId, status, plan, table, 0, 0, null, false, true, 0,
				plan == null ? null : plan.cutoff(), null, null, null, kind, sqlState, message, false);
	}

	/** @return a copy that says the result could not be recorded */
	RowPurgeTableResult withRecordFailed() {
		return new RowPurgeTableResult(policyId, status, plan, table, deletedRows, completedBatches, stopReason,
				deferredByLimit, remainingRowsMayExist, elapsedMillis, liveCutoff, approvedCutoff, effectiveCutoff,
				approvedPlanId, failureKind, sqlState, message, true);
	}

	/** @return the issues of the plan */
	public List<RowPurgePlanIssue> issues() {
		return plan == null ? List.of() : plan.issues();
	}
}
