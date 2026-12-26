/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.mysql.DialectHolder;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

class MySqlBulkUpsertProviderTest {
	@Test
	void resolvesProvider() {
		assertInstanceOf(MySqlBulkUpsertExecutor.class, BulkUpsertResolver.resolve(DialectHolder.mysql840Dialect));
	}

	@Test
	void resolvesSetBasedSnapshotProvider() {
		var executor = assertInstanceOf(MySqlSetBasedMigrationSnapshotExecutor.class,
				SetBasedMigrationSnapshotResolver.resolve(DialectHolder.mysql840Dialect));
		var table = new Table("orders");
		table.setCatalogName("def");
		table.setSchemaName("mydb");
		assertEquals("mydb.orders", executor.targetName(table));
		assertEquals("DROP TEMPORARY TABLE IF EXISTS `stage`", executor.cleanupStageSql("`stage`"));

		var conflict = new Table("orders");
		conflict.setCatalogName("other");
		conflict.setSchemaName("mydb");
		assertThrows(IllegalArgumentException.class, () -> executor.targetName(conflict));
	}
}
