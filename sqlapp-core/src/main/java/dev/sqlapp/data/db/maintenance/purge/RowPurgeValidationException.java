package dev.sqlapp.data.db.maintenance.purge;

import java.util.Objects;

/** A validation error whose stable code can be retained by planning. */
public final class RowPurgeValidationException extends IllegalArgumentException {

	private static final long serialVersionUID = 1L;
	private final RowPurgePlanIssue.Code code;

	public RowPurgeValidationException(RowPurgePlanIssue.Code code, String message) {
		super(code + ": " + message);
		this.code = Objects.requireNonNull(code, "code");
	}

	public RowPurgePlanIssue.Code code() {
		return code;
	}
}
