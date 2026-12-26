/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

/**
 * Explains why a statement's SQL text is or is not shown in a report.
 */
public enum StatementTextStatus {
	SHOWN,
	NOT_REQUESTED,
	NO_PRIVILEGE,
	DISCARDED,
	ENCRYPTED,
	RESTRICTED,
	NOT_MASKABLE
}
