/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

/**
 * Outcome of an offered check. A check that failed says nothing about the
 * Schema, so it is never shown as a check without findings.
 *
 * @param findings     number of findings
 * @param undetermined items that the check could not judge
 * @param policyFailed whether the policy of the command failed
 * @param details      full report, or the cause of a failure
 */
record SchemaCheck(State state, int findings, int undetermined, boolean policyFailed, String details) {
	enum State {
		NOT_CHECKED, NO_FINDINGS, FINDINGS, FAILED
	}

	static final SchemaCheck NOT_CHECKED = new SchemaCheck(State.NOT_CHECKED, 0, 0, false,
			"Not run, or an input has changed since.");

	static SchemaCheck completed(final int findings, final int undetermined, final boolean policyFailed,
			final String details) {
		return new SchemaCheck(findings == 0 && undetermined == 0 && !policyFailed ? State.NO_FINDINGS : State.FINDINGS,
				findings, undetermined, policyFailed, details);
	}

	static SchemaCheck failed(final String cause) {
		return new SchemaCheck(State.FAILED, 0, 0, false, cause);
	}

	/** @return whether the check completed for the present inputs */
	boolean known() {
		return state == State.NO_FINDINGS || state == State.FINDINGS;
	}

	String text() {
		return switch (state) {
		case NOT_CHECKED -> "Not checked";
		case NO_FINDINGS -> "Checked, no findings";
		case FAILED -> "Check failed, state unknown";
		case FINDINGS -> (findings == 0 ? "No findings" : findings + (findings == 1 ? " finding" : " findings"))
				+ (undetermined == 0 ? "" : ", " + undetermined + " could not be judged")
				+ (policyFailed ? " (policy failed)" : "");
		};
	}
}
