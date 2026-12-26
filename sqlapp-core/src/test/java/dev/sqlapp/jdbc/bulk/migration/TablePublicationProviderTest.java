/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.bulk.migration;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.AbstractDbTest;
import dev.sqlapp.data.schemas.Table;

class TablePublicationProviderTest extends AbstractDbTest {
	@Test
	void schemaAndTableBoundariesRemainDistinctForQuotedNames() {
		assertNotEquals(TablePublicationProvider.identity(new Table("c").setSchemaName("a.b")),
				TablePublicationProvider.identity(new Table("b.c").setSchemaName("a")));
	}

	@Test
	void anUnregisteredDialectCannotFallBackToUnsafePublication() throws Exception {
		testDb(connection -> assertThrows(IllegalArgumentException.class,
				() -> TablePublicationProvider.resolve(getDialect(connection))));
	}
}
