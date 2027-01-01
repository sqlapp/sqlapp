/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

class Db2AtomicTableReplacementProviderTest {

	@Test
	void startsAtVersion115() {
		var resolver = DialectResolver.getInstance();
		assertThrows(IllegalArgumentException.class,
				() -> AtomicTableReplacementProvider.resolve(resolver.getDialect("DB2", 11, 1, 0)));
		for (int[] version : new int[][] { { 11, 5 }, { 12, 1 } }) {
			var provider = AtomicTableReplacementProvider.resolve(resolver.getDialect("DB2", version[0], version[1], 0));
			assertInstanceOf(Db2AtomicTableReplacementProvider.class, provider);
			assertNull(provider.transactionIsolation());
		}
	}

	@Test
	void locksInStableOrder() {
		var provider = new Db2AtomicTableReplacementProvider();
		var a = new Table("a \"b").setSchemaName("S");
		var b = new Table("B").setSchemaName("S");
		var expected = List.of("LOCK TABLE \"S\".\"B\" IN EXCLUSIVE MODE",
				"LOCK TABLE \"S\".\"a \"\"b\" IN EXCLUSIVE MODE");
		assertEquals(expected, provider.lockSql(null, List.of(a, b)));
		assertEquals(expected, provider.lockSql(null, List.of(b, a, b)));
		assertThrows(IllegalArgumentException.class, () -> provider.lockSql(null, List.of(new Table("T"))));
	}
}
