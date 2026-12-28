/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.bulk;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.sqlserver.DialectHolder;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

class SqlServerBulkUpsertProviderTest {
	@Test
	void resolvesProvider() {
		assertInstanceOf(SqlServerBulkUpsertExecutor.class,
				BulkUpsertResolver.resolve(DialectHolder.defaultDialect2022));
		assertThrows(IllegalArgumentException.class,
				() -> BulkUpsertResolver.resolve(DialectHolder.defaultDialect2005));
	}

	@Test
	void resolvesSetBasedSnapshotAcrossSupportedVersions() {
		assertInstanceOf(SqlServerSetBasedMigrationSnapshotExecutor.class,
				SetBasedMigrationSnapshotResolver.resolve(DialectHolder.defaultDialect2005));
		assertInstanceOf(SqlServerSetBasedMigrationSnapshotExecutor.class,
				SetBasedMigrationSnapshotResolver.resolve(DialectHolder.defaultDialect2022));
	}
}
