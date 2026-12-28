/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.postgres.DialectHolder;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

class PostgresAtomicTableReplacementProviderTest {
	@Test
	void locksAllSelectedTablesInStableOrderWithConnectionLocalNames() {
		var dialect = DialectHolder.postgreSQL180;
		var provider = AtomicTableReplacementProvider.resolve(dialect);
		assertInstanceOf(PostgresAtomicTableReplacementProvider.class, provider);
		var child = new Table("Order detail").setSchemaName("sales").setCatalogName("target");
		var parent = new Table("order_header").setSchemaName("sales").setCatalogName("target");
		assertEquals(List.of("LOCK TABLE sales.\"Order detail\", sales.order_header IN EXCLUSIVE MODE"),
				provider.lockSql(dialect, List.of(parent, child)));
	}
}
