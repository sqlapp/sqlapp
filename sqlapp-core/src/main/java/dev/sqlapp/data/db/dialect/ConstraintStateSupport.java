/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect;

/** What an explicit true lifecycle request can establish on this constraint kind. */
public enum ConstraintStateSupport {
	/** Engine semantics guarantee true without a state-changing statement. */
	ALWAYS_TRUE,
	/** The requested state cannot be established or confirmed by this implementation. */
	UNKNOWN,
	/** Lifecycle SQL can establish the requested state. */
	MUTABLE
}
