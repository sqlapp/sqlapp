/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.bulk;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.saphana.DialectHolder;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

class SapHanaBulkInsertProviderTest {
	@Test
	void resolvesSapHanaProvider() {
		assertInstanceOf(SapHanaBulkInsertExecutor.class, BulkInsertResolver.resolve(DialectHolder.defaultDialect));
	}

	@Test
	void resolvesSetBasedSnapshotProvider() {
		final var executor = SetBasedMigrationSnapshotResolver.resolve(DialectHolder.defaultDialect);
		assertInstanceOf(SapHanaSetBasedMigrationSnapshotExecutor.class, executor);
		assertFalse(executor.supportsCallerTransactionAtomicity());
	}
}
