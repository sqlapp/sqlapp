/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.duckdb.DialectHolder;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;

/**
 * Row purge of DuckDB without a database. The behavior on a database is checked
 * by {@code DuckDbRowPurgeTest} in {@code sqlapp-core-dialect-test}.
 */
class DuckDbRowPurgeSupportTest {

	@Test
	void duckDbPurgesRows() {
		assertInstanceOf(DuckDbRowPurgeSupport.class, DialectHolder.defaultDialect.createRowPurgeSupport());
		assertInstanceOf(DuckDbMaintenanceSessionSupport.class,
				DialectHolder.defaultDialect.createMaintenanceSessionSupport());
	}

	@Test
	void classifiesTheErrorsByTheirMessage() {
		DuckDbRowPurgeSupport support = new DuckDbRowPurgeSupport(DialectHolder.defaultDialect);
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException(
				"Constraint Error: Violates foreign key constraint because key \"id: 1\" is still referenced")));
		assertEquals(FailureKind.LOCK_TIMEOUT,
				support.classify(new SQLException("TransactionContext Error: Conflict on tuple deletion!")));
		assertEquals(FailureKind.STATEMENT_TIMEOUT,
				support.classify(new SQLTimeoutException("INTERRUPT Error: Interrupted!")));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("Binder Error: no column")));
	}

	@Test
	void theQueryTimeoutIsRoundedUpToSeconds() {
		DuckDbMaintenanceSessionSupport session = new DuckDbMaintenanceSessionSupport();
		assertEquals(2, session.queryTimeoutSeconds(Duration.ofMillis(1500)));
		assertEquals(0, session.queryTimeoutSeconds(Duration.ZERO));
	}

	@Test
	void recommendsColumnarBatchSizeAndWarns() {
		assertEquals(50000, DuckDbRowPurgeSupport.COLUMNAR_BATCH_SIZE);
		assertEquals(dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue.Code.COLUMN_STORE_TABLE,
				DuckDbRowPurgeSupport.COLUMN_STORE.code());
	}
}
