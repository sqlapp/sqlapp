package dev.sqlapp.data.db.maintenance.index;

/**
 * A problem or a note of an index maintenance plan.
 *
 * @param severity {@code ERROR} makes the policy {@code VALIDATION_FAILED}
 * @param code     what kind of issue
 * @param message  details, naming the table or index
 */
public record IndexPlanIssue(Severity severity, Code code, String message) {

	public enum Severity {
		WARNING, ERROR
	}

	public enum Code {
		TABLE_NOT_FOUND, AMBIGUOUS_TABLE, EXCLUDE_MATCHES_NOTHING, DUPLICATE_POLICY_ID, DUPLICATE_POLICY_TABLE,
		INVALID_COMBINATION, DUPLICATE_MEASUREMENT, RESUMABLE_NOT_USED, PERMISSION_DENIED, UNSUPPORTED,
		MEASUREMENT_FAILED, PAUSED_REBUILD
	}

	static IndexPlanIssue error(Code code, String message) {
		return new IndexPlanIssue(Severity.ERROR, code, message);
	}

	static IndexPlanIssue warning(Code code, String message) {
		return new IndexPlanIssue(Severity.WARNING, code, message);
	}
}
