/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.bulk;

import java.util.Objects;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.jdbc.bulk.migration.BulkMigrationJobResult;

/**
 * Raised when migration committed but a following verification operation
 * failed.
 */
public class BulkMigrationPostExecutionException extends CommandException {
	private static final long serialVersionUID = 1L;
	private final BulkMigrationJobResult migrationResult;

	public BulkMigrationPostExecutionException(final BulkMigrationJobResult migrationResult, final Throwable cause) {
		super("Bulk migration completed, but post-execution verification failed",
				Objects.requireNonNull(cause, "cause"));
		this.migrationResult = Objects.requireNonNull(migrationResult, "migrationResult");
	}

	/** Returns the committed migration result. */
	public BulkMigrationJobResult getMigrationResult() {
		return migrationResult;
	}
}
