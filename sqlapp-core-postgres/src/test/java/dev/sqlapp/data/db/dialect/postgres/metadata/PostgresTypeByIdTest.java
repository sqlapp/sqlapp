/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.metadata;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PostgresTypeByIdTest {
	@Test
	void missingTypeIdNeverReachesTheQuery() {
		for (final String id : new String[] { null, "", "-1", "4294967296" })
			assertThrows(IllegalArgumentException.class, () -> PostgresUtils.getTypeInfoById(null, null, id));
	}

	@Test
	void rulesAcceptSeveralSchemas() {
		final var node = dev.sqlapp.data.db.metadata.SqlNodeCache.getInstance(PostgresRuleReader.class).getString("rules.sql");
		assertTrue(node.eval(Map.of("schemaName", List.of("a", "b"), "ruleName", "r")).getSql()
				.contains("r.schemaname IN (?,?)"));
	}
}
