/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.model;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

class CockroachMigrationModelExecutorTest {
	@Test
	void providerKeepsProductAndEngineBoundaries() {
		var provider = new CockroachMigrationModelExecutorProvider();
		assertTrue(provider.supports(new dev.sqlapp.data.db.dialect.cockroach.CockroachDB()));
		assertFalse(provider.supports(dev.sqlapp.data.db.dialect.postgres.DialectHolder.postgreSQL150));
		assertFalse(provider.supports(dev.sqlapp.data.db.dialect.postgres.DialectHolder.postgreSQL110));
		assertInstanceOf(CockroachMigrationModelExecutor.class,
				MigrationModelExecutorResolver.resolve(new dev.sqlapp.data.db.dialect.cockroach.CockroachDB()));
	}
}
