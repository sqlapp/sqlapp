/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.diagnostics;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.health.HealthCheckResult;
import dev.sqlapp.data.diagnostics.FailureKind;

/**
 * Failure of {@link CheckDatabaseHealthCommand}.
 * {@link FailureKind#POLICY_FAILED} means that the check completed and the
 * reports were written; the result is available. Every other kind is an
 * execution failure.
 */
public class HealthCheckCommandException extends CommandException {
	private static final long serialVersionUID = 1L;

	private final FailureKind failureKind;
	private final transient HealthCheckResult result;

	public HealthCheckCommandException(final FailureKind failureKind, final String message,
			final HealthCheckResult result, final Throwable cause) {
		super(message, cause);
		this.failureKind = failureKind;
		this.result = result;
	}

	public FailureKind getFailureKind() {
		return failureKind;
	}

	/**
	 * @return the result of a completed run, or {@code null} for an execution
	 *         failure
	 */
	public HealthCheckResult getResult() {
		return result;
	}
}
