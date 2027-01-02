/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

class VerticaAtomicTableReplacementProviderTest {
	@Test
	void statements() {
		var resolver = DialectResolver.getInstance();
		var dialect = resolver.getDialect("Vertica Database", 25, 1);
		var provider = AtomicTableReplacementProvider.resolve(dialect);
		assertInstanceOf(VerticaAtomicTableReplacementProvider.class, provider);
		assertThrows(IllegalArgumentException.class,
				() -> AtomicTableReplacementProvider.resolve(resolver.getDialect("Vertica Database", 8, 0)));
		// the projections of every table exist before the first lock
		assertEquals(List.of("INSERT INTO \"s\".\"a\"\"b\" SELECT * FROM \"s\".\"a\"\"b\" WHERE FALSE",
				"INSERT INTO \"s\".\"z\" SELECT * FROM \"s\".\"z\" WHERE FALSE",
				"LOCK TABLE \"s\".\"a\"\"b\" IN EXCLUSIVE MODE", "LOCK TABLE \"s\".\"z\" IN EXCLUSIVE MODE"),
				provider.lockSql(dialect, List.of(table("z"), table("a\"b"), table("z"))));
		assertEquals("DELETE FROM s.z", provider.deleteFrom("s.z", "t"));
		assertEquals("s.z", provider.deleteQualifier("s.z", "t"));
		assertThrows(IllegalArgumentException.class, () -> provider.lockSql(dialect, List.of(new Table("z"))));
	}

	private static Table table(String name) {
		return new Table(name).setSchemaName("s");
	}
}
