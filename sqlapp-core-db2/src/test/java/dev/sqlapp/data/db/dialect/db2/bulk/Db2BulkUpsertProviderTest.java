/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.bulk;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.db2.DialectHolder;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;

class Db2BulkUpsertProviderTest {
	@Test
	void resolvesProvider() {
		assertInstanceOf(Db2BulkUpsertExecutor.class, BulkUpsertResolver.resolve(DialectHolder.Db2_1215Dialect));
	}
}
