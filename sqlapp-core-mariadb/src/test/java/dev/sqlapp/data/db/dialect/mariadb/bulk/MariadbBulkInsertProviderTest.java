/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.bulk;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.mariadb.DialectHolder;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;
import dev.sqlapp.data.db.dialect.mysql.bulk.MySqlSetBasedMigrationSnapshotExecutor;

class MariadbBulkInsertProviderTest {
	@Test
	void resolvesMariaDbProviderAheadOfInheritedMySqlProvider() {
		assertInstanceOf(MariadbBulkInsertExecutor.class,
				BulkInsertResolver.resolve(DialectHolder.mariadb11_80Dialect));
	}

	@Test
	void reusesMySqlSetBasedSnapshotProvider() {
		assertInstanceOf(MySqlSetBasedMigrationSnapshotExecutor.class,
				SetBasedMigrationSnapshotResolver.resolve(DialectHolder.mariadb11_80Dialect));
	}
}
