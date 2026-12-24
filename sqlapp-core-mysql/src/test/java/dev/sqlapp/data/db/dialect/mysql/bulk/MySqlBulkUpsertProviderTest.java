/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.bulk;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.mysql.DialectHolder;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

class MySqlBulkUpsertProviderTest {
	@Test
	void resolvesProvider() {
		assertInstanceOf(MySqlBulkUpsertExecutor.class, BulkUpsertResolver.resolve(DialectHolder.mysql840Dialect));
	}

	@Test
	void resolvesSetBasedSnapshotProvider() {
		assertInstanceOf(MySqlSetBasedMigrationSnapshotExecutor.class,
				SetBasedMigrationSnapshotResolver.resolve(DialectHolder.mysql840Dialect));
	}
}
