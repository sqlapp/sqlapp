/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

/**
 * Controls whether masked statement text is included in the report.
 * There is no mode that outputs unmasked literals.
 */
public enum StatementTextMode {
	/** Include masked SQL text and its fingerprint. */
	MASKED,
	/** Include identifiers only; omit SQL text. */
	NONE
}
