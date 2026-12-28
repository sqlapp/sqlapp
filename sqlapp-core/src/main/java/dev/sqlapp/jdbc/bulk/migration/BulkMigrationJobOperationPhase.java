/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.bulk.migration;

/** Phase in which a planned migration operation runs. */
public enum BulkMigrationJobOperationPhase {
	BEFORE, AFTER, RESTORE
}
