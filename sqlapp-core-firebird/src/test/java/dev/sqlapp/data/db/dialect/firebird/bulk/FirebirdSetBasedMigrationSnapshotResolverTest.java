/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.bulk;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.firebird.DialectHolder;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

class FirebirdSetBasedMigrationSnapshotResolverTest {
	@Test
	void usesStreamingFallbackBefore30() {
		assertTrue(SetBasedMigrationSnapshotResolver.find(DialectHolder.defaultDialect).isEmpty());
		assertTrue(SetBasedMigrationSnapshotResolver.find(DialectHolder.defaultDialect25).isEmpty());
		assertInstanceOf(FirebirdSetBasedMigrationSnapshotExecutor.class,
				SetBasedMigrationSnapshotResolver.resolve(DialectHolder.defaultDialect30));
		assertInstanceOf(FirebirdSetBasedMigrationSnapshotExecutor.class,
				SetBasedMigrationSnapshotResolver.resolve(DialectHolder.defaultDialect50));
	}
}
