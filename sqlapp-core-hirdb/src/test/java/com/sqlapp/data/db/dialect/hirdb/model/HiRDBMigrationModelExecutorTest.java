/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.hirdb.model;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.hirdb.DialectHolder;
import com.sqlapp.jdbc.bulk.MigrationModelExecutorResolver;

class HiRDBMigrationModelExecutorTest {
	@Test
	void providerRegistersHiRDBWithPerModelPublicationContract() {
		var executor = MigrationModelExecutorResolver.resolve(DialectHolder.defaultDialect);
		assertInstanceOf(HiRDBMigrationModelExecutor.class, executor);
		assertFalse(executor.supportsTransactions());
		assertFalse(executor.supportsTreeSteps());
		assertTrue(executor.supportsStorage(com.sqlapp.data.schemas.migration.MigrationModel.Storage.DEFAULT));
	}
}
