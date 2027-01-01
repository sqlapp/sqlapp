/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

class OracleAtomicTableReplacementProviderTest {

	@Test
	void startsAtVersion12() {
		var resolver = DialectResolver.getInstance();
		assertThrows(IllegalArgumentException.class,
				() -> AtomicTableReplacementProvider.resolve(resolver.getDialect("Oracle", 11, 2, 0)));
		for (int major : new int[] { 12, 18, 19, 21, 23 }) {
			var provider = AtomicTableReplacementProvider.resolve(resolver.getDialect("Oracle", major, 1, 0));
			assertInstanceOf(OracleAtomicTableReplacementProvider.class, provider);
			assertEquals(Connection.TRANSACTION_READ_COMMITTED, provider.transactionIsolation());
		}
	}

	@Test
	void locksInStableOrder() {
		var provider = new OracleAtomicTableReplacementProvider();
		var a = new Table("a b").setSchemaName("S");
		var b = new Table("B").setSchemaName("S");
		var expected = List.of("LOCK TABLE \"S\".\"B\" IN EXCLUSIVE MODE", "LOCK TABLE \"S\".\"a b\" IN EXCLUSIVE MODE");
		assertEquals(expected, provider.lockSql(null, List.of(a, b)));
		assertEquals(expected, provider.lockSql(null, List.of(b, a, b)));
		assertThrows(IllegalArgumentException.class, () -> provider.lockSql(null, List.of(new Table("T"))));
		assertThrows(IllegalArgumentException.class,
				() -> provider.lockSql(null, List.of(new Table("T\" x").setSchemaName("S"))));
	}
}
