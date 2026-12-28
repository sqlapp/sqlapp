/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

/**
 * Thrown when slow query statistics cannot be read due to unsupported dialect,
 * missing extension or configuration, invalid options or missing privileges.
 * Messages must never include SQL literals from reported statements.
 */
public class SlowQueryException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public SlowQueryException(String message) {
		super(message);
	}

	public SlowQueryException(String message, Throwable cause) {
		super(message, cause);
	}
}
