/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.client;

import com.sqlapp.data.schemas.Table;

/** A source-owned Schema row iterator and its completion evidence. */
interface RowInput {
	default boolean hasVariableColumns() {
		return false;
	}

	default Long executeBatches(final java.sql.Connection connection) throws java.sql.SQLException {
		throw new UnsupportedOperationException("This input has fixed columns");
	}

	Table table();

	RuntimeException failure();

	default RuntimeException failure(final Throwable primary) {
		return failure();
	}

	ImportException.Reason failureReason();

	default ImportException exception(final String message, final ImportException.Reason reason,
			final ImportResult result, final Throwable cause) {
		return new ImportException(message, reason, result, cause);
	}

	/**
	 * Must succeed before target commit or staged apply, even if a provider hid an
	 * iterator failure.
	 */
	default void complete() {
		if (failure() != null) {
			throw failure();
		}
	}
}
