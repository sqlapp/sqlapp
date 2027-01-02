/* Copyright (C) 2026-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.db2.i.bulk.Db2IBulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkInsertMethod;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkUpsertResolver;
import dev.sqlapp.jdbc.bulk.JdbcBatchBulkInsertExecutor;

class Db2IBulkResolutionTest {

	@Test
	void hostReleasesUsePortableBatchWithoutSelectingLuwStaging() {
		for (var dialect : List.of(new Db2I74(), new Db2I75(), new Db2I76())) {
			assertInstanceOf(JdbcBatchBulkInsertExecutor.class,
					BulkInsertResolver.resolve(dialect, BulkInsertMethod.AUTO));
			assertInstanceOf(JdbcBatchBulkInsertExecutor.class,
					BulkInsertResolver.resolve(dialect, BulkInsertMethod.JDBC_BATCH));
			assertThrows(IllegalArgumentException.class,
					() -> BulkInsertResolver.resolve(dialect, BulkInsertMethod.NATIVE));
			assertInstanceOf(Db2IBulkUpsertExecutor.class, BulkUpsertResolver.resolve(dialect));
		}
	}
}
