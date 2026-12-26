/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hirdb.model;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.hirdb.DialectHolder;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

class HiRDBMigrationModelExecutorTest {
	@Test
	void providerRegistersHiRDBWithPerModelPublicationContract() {
		var executor = MigrationModelExecutorResolver.resolve(DialectHolder.defaultDialect);
		assertInstanceOf(HiRDBMigrationModelExecutor.class, executor);
		assertFalse(executor.supportsTransactions());
		assertFalse(executor.supportsTreeSteps());
		assertTrue(executor.supportsStorage(dev.sqlapp.data.schemas.migration.MigrationModel.Storage.DEFAULT));
	}
}
