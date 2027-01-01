package dev.sqlapp.data.db.maintenance.statistics;

/**
 * A problem or a note of a statistics maintenance plan.
 *
 * @param severity {@code ERROR} makes the policy {@code VALIDATION_FAILED}
 * @param code     what kind of issue
 * @param message  details, naming the table or statistics
 */
public record StatisticsPlanIssue(Severity severity, Code code, String message) {

	public enum Severity {
		WARNING, ERROR
	}

	public enum Code {
		TABLE_NOT_FOUND, AMBIGUOUS_TABLE, EXCLUDE_MATCHES_NOTHING, DUPLICATE_POLICY_ID, DUPLICATE_POLICY_TABLE,
		SAMPLE_NOT_SUPPORTED, NOT_MEASURED, UNSUPPORTED
	}

	static StatisticsPlanIssue error(Code code, String message) {
		return new StatisticsPlanIssue(Severity.ERROR, code, message);
	}

	static StatisticsPlanIssue warning(Code code, String message) {
		return new StatisticsPlanIssue(Severity.WARNING, code, message);
	}
}
