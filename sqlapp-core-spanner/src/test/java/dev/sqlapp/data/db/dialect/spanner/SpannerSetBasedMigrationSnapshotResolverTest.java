/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner;

import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

class SpannerSetBasedMigrationSnapshotResolverTest {
	@Test
	void usesStreamingFallback() {
		assertTrue(SetBasedMigrationSnapshotResolver.find(DialectHolder.defaultDialect).isEmpty());
	}
}
