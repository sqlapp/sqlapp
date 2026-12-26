/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.util.Objects;

import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * State of a constraint, as read from the catalog.
 *
 * @param target the constraint, with its table or domain as the parent
 * @param kind   kind for the report, for example {@code foreign key}
 * @param status what the catalog says
 * @param action how this database validates or enforces the constraint;
 *               required unless the status is {@link Status#VALID}
 */
public record ConstraintState(DiagnosticTarget target, String kind, Status status, String action) {

	/** What the catalog says about a constraint. */
	public enum Status {
		/** Nothing to report. */
		VALID,
		/** Checked for new rows, but not known to hold for every existing row. */
		NOT_VALIDATED,
		/** Not checked at all. */
		NOT_ENFORCED
	}

	public ConstraintState {
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(kind, "kind");
		Objects.requireNonNull(status, "status");
		if (status != Status.VALID) {
			Objects.requireNonNull(action, "action");
		}
	}
}
