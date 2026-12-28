/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

/**
 * How a statement was matched between baseline and current reports.
 */
public enum StatementMatchKind {
	MATCHED_BY_IDENTIFIER,
	MATCHED_BY_TEXT,
	ONLY_IN_BASELINE,
	ONLY_IN_CURRENT
}
