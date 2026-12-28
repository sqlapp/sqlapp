package dev.sqlapp.data.db.maintenance.index;

import java.util.Objects;

import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * The result of an apply for one index partition, or for a whole table or
 * policy when nothing of it was measured ({@code item == null}).
 *
 * @param policyId      the policy
 * @param table         the table, or {@code null} for a whole policy
 * @param item          the live decision, or {@code null}
 * @param status        the outcome
 * @param executedSql   the statement that ran, or {@code null}
 * @param elapsedMillis time of the statement
 * @param sqlState      SQLSTATE of a failure, or {@code null}
 * @param message       why, or {@code null}
 */
public record IndexItemResult(String policyId, TableIdentity table, IndexPlanItem item, Status status,
		String executedSql, long elapsedMillis, String sqlState, String message) {

	public IndexItemResult {
		Objects.requireNonNull(policyId, "policyId");
		Objects.requireNonNull(status, "status");
	}

	/** Outcome for an index partition. */
	public enum Status {
		/** Reorganized, rebuilt, resumed or aborted. */
		APPLIED(false),
		/** Nothing was needed. */
		NO_CHANGE(false),
		/** Never maintained; see the reason. */
		EXCLUDED(false),
		/** Needed {@code INDEX_REBUILD_OFFLINE}, which the apply does not allow. */
		NOT_ALLOWED(false),
		/** Not in the approved plan, or heavier than approved ({@code DRIFTED}). */
		NOT_APPROVED(false),
		/** Another run holds the lock of the table. */
		DEFERRED_CONCURRENT(false),
		/** The run budget was used up; a resumable rebuild was paused. */
		DEFERRED_BUDGET(false),
		/** Not possible on this database or for this index. */
		UNSUPPORTED(false),
		/** The policy, its tables or the measurement are invalid. */
		VALIDATION_FAILED(true),
		/** A check before the operation failed, such as a missing permission. */
		NOT_APPLIED(true),
		/** The operation failed. */
		FAILED(true);

		private final boolean failure;

		Status(boolean failure) {
			this.failure = failure;
		}

		/** @return whether the apply fails on it */
		public boolean isFailure() {
			return failure;
		}
	}
}
