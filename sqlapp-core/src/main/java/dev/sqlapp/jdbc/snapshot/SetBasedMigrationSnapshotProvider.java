/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.snapshot;

import dev.sqlapp.data.db.dialect.Dialect;

/** SPI for dialect-owned set-based SCD2 implementations. */
public interface SetBasedMigrationSnapshotProvider {
	boolean supports(Dialect dialect);

	SetBasedMigrationSnapshotExecutor create(Dialect dialect);
}
