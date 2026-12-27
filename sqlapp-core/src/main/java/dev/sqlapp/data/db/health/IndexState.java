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
 * @param action what to do about it on this database, or {@code null} for the
 *               general advice of the rule
 */
public record IndexState(DiagnosticTarget target, Status status, String detail, String action) {

	/** What the catalog says about an index. */
	public enum Status {
		/** In use by the database, or being built now. */
		USABLE,
		/** Left unusable by another operation, such as a failed concurrent build. */
		INVALID,
		/** Invalid, but an operation that could explain it may be running. */
		UNDECIDED,
		/** Disabled on purpose or by another operation. */
		DISABLED,
		/** Index of a partitioned table that is not complete. */
		INCOMPLETE_PARTITIONED,
		/** The server does not show the indexes of the table, which is the target. */
		UNREADABLE
	}

	public IndexState {
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(status, "status");
	}

	/** A state with the general advice of the rule. */
	public IndexState(final DiagnosticTarget target, final Status status, final String detail) {
		this(target, status, detail, null);
	}
}
