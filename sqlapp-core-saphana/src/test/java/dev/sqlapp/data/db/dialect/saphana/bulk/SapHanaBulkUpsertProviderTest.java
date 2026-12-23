/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.bulk;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.saphana.DialectHolder;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;

class SapHanaBulkUpsertProviderTest {
	@Test
	void resolvesProvider() {
		assertInstanceOf(SapHanaBulkUpsertExecutor.class, BulkUpsertResolver.resolve(DialectHolder.defaultDialect));
	}
}
