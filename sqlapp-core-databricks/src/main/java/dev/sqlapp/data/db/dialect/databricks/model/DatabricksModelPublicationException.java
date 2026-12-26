/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.model;

import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/**
 * A Databricks model publication whose outcome needs review before a retry.
 */
public final class DatabricksModelPublicationException extends MigrationModelPublicationException {
	private static final long serialVersionUID = 1L;

	DatabricksModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("Databricks", outcome, target, cause);
	}
}
