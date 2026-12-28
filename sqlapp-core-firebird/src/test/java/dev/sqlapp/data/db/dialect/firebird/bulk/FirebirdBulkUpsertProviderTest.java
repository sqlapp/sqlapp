/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.bulk;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.firebird.DialectHolder;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;

class FirebirdBulkUpsertProviderTest {
	@Test
	void resolvesProvider() {
		assertInstanceOf(FirebirdBulkUpsertExecutor.class, BulkUpsertResolver.resolve(DialectHolder.defaultDialect50));
	}
}
