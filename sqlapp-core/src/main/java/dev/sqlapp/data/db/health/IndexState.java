/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.util.Objects;

import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * State of an index, as read from the catalog.
 *
 * @param target the index, with its table as the parent
 * @param status what the catalog says
 * @param detail extra fact for the reason of a finding or an undecided state, or
 *               {@code null}
 */
public record IndexState(DiagnosticTarget target, Status status, String detail) {

	/** What the catalog says about an index. */
	public enum Status {
		/** In use by the database, or being built now. */
		USABLE,
		/** Remainder of a failed concurrent operation. */
		INVALID,
		/** Invalid, but an operation that could explain it may be running. */
		UNDECIDED,
		/** Disabled on purpose or by another operation. */
		DISABLED,
		/** Index of a partitioned table that is not complete. */
		INCOMPLETE_PARTITIONED
	}

	public IndexState {
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(status, "status");
	}
}
