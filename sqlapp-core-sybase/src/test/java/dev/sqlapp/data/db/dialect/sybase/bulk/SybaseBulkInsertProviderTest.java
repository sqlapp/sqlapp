/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.bulk;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.sybase.DialectHolder;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

class SybaseBulkInsertProviderTest {
	@Test
	void resolvesSybaseProvider() {
		assertInstanceOf(SybaseBulkInsertExecutor.class, BulkInsertResolver.resolve(DialectHolder.defaultDialect));
	}

	@Test
	void resolvesSybaseUpsertProvider() {
		assertInstanceOf(SybaseBulkUpsertExecutor.class, BulkUpsertResolver.resolve(DialectHolder.defaultDialect));
	}

	@Test
	void resolvesSetBasedMigrationSnapshotProvider() {
		final var executor = SetBasedMigrationSnapshotResolver.resolve(DialectHolder.defaultDialect);
		assertInstanceOf(SybaseSetBasedMigrationSnapshotExecutor.class, executor);
		assertFalse(executor.supportsCallerTransactionAtomicity());
	}
}
