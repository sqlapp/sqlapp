/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

class FirebirdAtomicTableReplacementProviderTest {
	@Test
	void reservation() {
		var resolver = DialectResolver.getInstance();
		var dialect = resolver.getDialect("Firebird 4.0", 4, 0);
		var provider = AtomicTableReplacementProvider.resolve(dialect);
		assertInstanceOf(FirebirdAtomicTableReplacementProvider.class, provider);
		assertThrows(IllegalArgumentException.class,
				() -> AtomicTableReplacementProvider.resolve(resolver.getDialect("Firebird 3.0", 3, 0)));
		assertEquals(
				List.of("SET TRANSACTION READ WRITE WAIT ISOLATION LEVEL READ COMMITTED "
						+ "RESERVING \"a\"\"b\", \"z\" FOR PROTECTED WRITE"),
				provider.lockSql(dialect, List.of(new Table("z"), new Table("a\"b"), new Table("z"))));
		assertThrows(IllegalArgumentException.class, () -> provider.lockSql(dialect, List.of(new Table(" "))));
	}
}
