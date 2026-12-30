package dev.sqlapp.data.db.maintenance.purge;

import java.util.Objects;

/** A policy- or metadata-validation diagnostic; no SQL is executed. */
public record RowPurgePlanIssue(Severity severity, Code code, String message) {

	public enum Severity {
		WARNING, ERROR
	}

	public enum Code {
		TABLE_NOT_FOUND, AMBIGUOUS_TABLE, DUPLICATE_POLICY_ID, DUPLICATE_TABLE_TARGET, UNSUPPORTED, UNSUPPORTED_OPTION,
		COLUMN_NOT_FOUND, AMBIGUOUS_COLUMN, UNSUPPORTED_COLUMN_TYPE, UNSUPPORTED_ALIGNMENT, LOCAL_TIME_NOT_UNIQUE,
		INVALID_CUTOFF, INVALID_FILTER, NO_UNIQUE_KEY, MISSING_INDEX, REFERENCED_BY_FOREIGN_KEY,
		FOREIGN_KEY_CASCADE_DISALLOWED, FOREIGN_KEY_PRESENT, FOREIGN_KEY_RULE_UNKNOWN, DELETE_TRIGGER_PRESENT,
		/** The run lock keeps apart only the runs of one JVM. */
		IN_JVM_RUN_LOCK,
		/** A setting of the connection makes the batch strategy unsafe. */
		UNSAFE_EXECUTION_SETTING,
		/** The rows could not be counted. */
		COUNT_FAILED,
		/** The table was not found again in the database. */
		TABLE_IDENTITY_UNKNOWN,
		/**
		 * The database does not detect every change that another transaction has
		 * made to a row and not committed: such a row may be deleted, and the
		 * change lost.
		 */
		CONCURRENT_UPDATE_UNDETECTED,
		/**
		 * The table uses columnar storage or has a columnstore index: batched
		 * deletes leave deleted-row or delta-store overhead until merged or
		 * reorganized, and partition drop may be preferable.
		 */
		COLUMN_STORE_TABLE
	}

	public RowPurgePlanIssue {
		Objects.requireNonNull(severity, "severity");
		Objects.requireNonNull(code, "code");
		Objects.requireNonNull(message, "message");
	}

	public boolean isError() {
		return severity == Severity.ERROR;
	}
}
