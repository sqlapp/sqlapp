/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.bulk;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.db2.DialectHolder;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

class Db2BulkInsertProviderTest {
	@Test
	void resolvesDb2Provider() {
		assertInstanceOf(Db2BulkInsertExecutor.class, BulkInsertResolver.resolve(DialectHolder.Db2_1215Dialect));
	}

	@Test
	void resolvesSetBasedSnapshotProvider() {
		assertInstanceOf(Db2SetBasedMigrationSnapshotExecutor.class,
				SetBasedMigrationSnapshotResolver.resolve(DialectHolder.Db2_1215Dialect));
	}
}
