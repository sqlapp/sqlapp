/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.bulk;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.oracle.DialectHolder;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;

class OracleBulkUpsertProviderTest {
	@Test
	void resolvesProvider() {
		assertInstanceOf(OracleBulkUpsertExecutor.class, BulkUpsertResolver.resolve(DialectHolder.oracle23aiDialect));
	}
}
