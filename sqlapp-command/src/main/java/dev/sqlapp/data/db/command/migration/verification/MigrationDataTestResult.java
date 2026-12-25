/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package dev.sqlapp.data.db.command.migration.verification;

import dev.sqlapp.data.db.command.migration.schema.Status;

import java.util.List;

import dev.sqlapp.data.schemas.migration.MigrationDataTestDefinition;

/** Stable result of one migration data test. */
public record MigrationDataTestResult(String id, MigrationDataTestDefinition.Type type, MigrationDataTestDefinition.Severity severity,
		Status status, long failures, List<List<Object>> samples) {

	public MigrationDataTestResult {
		samples = List.copyOf(samples);
	}

	public enum Status {
		PASS, WARN, ERROR
	}
}
