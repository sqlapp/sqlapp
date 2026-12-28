/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.util.List;

/**
 * A Java bulk input failure; earlier batches may have executed. Inspect the
 * transaction outcome.
 */
public final class BulkInputException extends ImportException {
	private static final long serialVersionUID = 1L;
	private final transient List<ImportError> errors;

	BulkInputException(final String message, final Reason reason, final ImportResult result, final Throwable cause,
			final List<ImportError> errors) {
		super(message, reason, result, cause);
		this.errors = List.copyOf(errors);
	}

	/** Java record numbers are one-based; values are never included. */
	public List<ImportError> getErrors() {
		return errors;
	}
}
