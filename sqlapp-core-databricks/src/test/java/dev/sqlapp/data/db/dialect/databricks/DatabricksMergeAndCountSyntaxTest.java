/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.jdbc.sql.count.CountSqlConverter;

class DatabricksMergeAndCountSyntaxTest {

	@Test
	void declaresNativeUpsertAndCountSyntax() {
		final Dialect dialect = DialectResolver.getInstance().getDialect("Databricks", 14, 1);
		assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, dialect.getNativeUpsertStrategy());
		assertNotNull(dialect.getCountSqlSyntax());
		assertEquals("COUNT(*)", dialect.getCountSqlSyntax().getCountExpression());
		assertEquals(
				"SELECT COUNT(*) FROM (\nSELECT `id` FROM `t` WHERE a = 'x\\' ORDER BY'\n) sqlapp_count",
				CountSqlConverter
						.convert("SELECT `id` FROM `t` WHERE a = 'x\\' ORDER BY' ORDER BY `id`",
								dialect.getCountSqlSyntax())
						.sql());
		assertEquals("SELECT COUNT(*) FROM (\nSELECT /* outer /* inner ORDER BY */ */ `id` FROM `t`\n) sqlapp_count",
				CountSqlConverter
						.convert("SELECT /* outer /* inner ORDER BY */ */ `id` FROM `t` ORDER BY `id`",
								dialect.getCountSqlSyntax())
						.sql());
	}
}
