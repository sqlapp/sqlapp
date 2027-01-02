package dev.sqlapp.data.db.maintenance.statistics;

import java.util.Objects;

import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * The result of an apply for one statistics object, or for a whole table or
 * policy ({@code item == null}).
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
public record StatisticsItemResult(String policyId, TableIdentity table, StatisticsPlanItem item, Status status,
		String executedSql, long elapsedMillis, String sqlState, String message) {

	public StatisticsItemResult {
		Objects.requireNonNull(policyId, "policyId");
		Objects.requireNonNull(status, "status");
	}

	/** Outcome for a statistics object. */
	public enum Status {
		/** Updated. */
		APPLIED(false),
		/** Not stale. */
		NO_CHANGE(false),
		/** Never maintained; see the message. */
		EXCLUDED(false),
		/** Not in the approved plan ({@code DRIFTED}). */
		NOT_APPROVED(false),
		/** Another run holds the lock of the table. */
		DEFERRED_CONCURRENT(false),
		/** The run budget was used up. */
		DEFERRED_BUDGET(false),
		/** Not possible on this database. */
		UNSUPPORTED(false),
		/** The policy, its tables or the measurement are invalid. */
		VALIDATION_FAILED(true),
		/** A check before the update failed, such as a missing permission. */
		NOT_APPLIED(true),
		/** The update failed. */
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
