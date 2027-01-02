/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

class SybaseAtomicTableReplacementProviderTest {
	@Test
	void statements() {
		var resolver = DialectResolver.getInstance();
		var dialect = resolver.getDialect("Adaptive Server Enterprise", 16, 0);
		var provider = AtomicTableReplacementProvider.resolve(dialect);
		assertInstanceOf(SybaseAtomicTableReplacementProvider.class, provider);
		assertThrows(IllegalArgumentException.class, () -> AtomicTableReplacementProvider
				.resolve(resolver.getDialect("Adaptive Server Enterprise", 15, 0)));
		assertEquals(List.of("LOCK TABLE [dbo].[a]]b] IN EXCLUSIVE MODE", "LOCK TABLE [dbo].[z] IN EXCLUSIVE MODE"),
				provider.lockSql(dialect, List.of(table("z"), table("a]b"), table("z"))));
		assertEquals("DELETE [dbo].[z] FROM [dbo].[z] t", provider.deleteFrom("[dbo].[z]", "t"));
		assertThrows(IllegalArgumentException.class, () -> provider.lockSql(dialect, List.of(new Table("z"))));
	}

	private static Table table(String name) {
		return new Table(name).setSchemaName("dbo");
	}
}
