/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.bulk;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.informix.DialectHolder;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

class InformixBulkInsertProviderTest {
	@Test
	void resolvesProvider() {
		assertInstanceOf(InformixBulkInsertExecutor.class, BulkInsertResolver.resolve(DialectHolder.defaultDialect));
	}

	@Test
	void resolvesUpsertProvider() {
		assertInstanceOf(InformixBulkUpsertExecutor.class, BulkUpsertResolver.resolve(DialectHolder.defaultDialect));
	}

	@Test
	void resolvesSetBasedMigrationSnapshotProvider() {
		assertInstanceOf(InformixSetBasedMigrationSnapshotExecutor.class,
				SetBasedMigrationSnapshotResolver.resolve(DialectHolder.defaultDialect));
	}
}
