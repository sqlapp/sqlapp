/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix;

import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

class PhoenixSetBasedMigrationSnapshotResolverTest {
	@Test
	void usesStreamingFallbackAcrossSupportedVersions() {
		assertTrue(SetBasedMigrationSnapshotResolver.find(DialectHolder.defaultDialect).isEmpty());
		assertTrue(SetBasedMigrationSnapshotResolver.find(DialectHolder.defaultDialect5_3_1).isEmpty());
	}
}
