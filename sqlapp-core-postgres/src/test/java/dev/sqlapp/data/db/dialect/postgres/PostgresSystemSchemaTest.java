/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;

class PostgresSystemSchemaTest {
	@Test void serverAndSessionNamespacesAreClassifiedWithoutChangingDiscovery() {
		var reader = DialectResolver.getInstance().getDialect("PostgreSQL", 18, 0, null).getCatalogReader().getSchemaReader();
		for (String name : new String[] {"pg_catalog", "information_schema", "pg_toast", "pg_temp_3", "pg_toast_temp_3"}) {
			assertTrue(reader.isSystemSchema(name), name);
		}
		assertFalse(reader.isSystemSchema("public"));
		assertFalse(reader.isSystemSchema("app_pg_temp_3"));
		assertFalse(reader.isSystemSchema(null));
	}
}
