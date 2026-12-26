/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.time.Duration;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.firebird.DialectHolder;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;

class FirebirdRowPurgeSupportTest {

	@Test
	void firebird4AndLaterPurgeRows() {
		assertNull(DialectHolder.defaultDialect30.createRowPurgeSupport());
		assertNotNull(DialectHolder.defaultDialect40.createRowPurgeSupport());
		assertNotNull(DialectHolder.defaultDialect50.createRowPurgeSupport());
		assertTrue(DialectHolder.defaultDialect40
				.createMaintenanceSessionSupport() instanceof FirebirdMaintenanceSessionSupport);
		assertTrue(DialectHolder.defaultDialect40.createRowPurgeSupport().isInJvmRunLock());
	}

	/** Slots of two bits from bit 1, less one for BEFORE: 1 insert, 2 update, 3 delete. */
	@Test
	void decodesTheTriggerTypes() {
		assertTrue(FirebirdRowPurgeSupport.firesOnDelete(5));
		assertTrue(FirebirdRowPurgeSupport.firesOnDelete(6));
		assertFalse(FirebirdRowPurgeSupport.firesOnDelete(1));
		assertFalse(FirebirdRowPurgeSupport.firesOnDelete(4));
		assertTrue(FirebirdRowPurgeSupport.firesOnDelete((2 << 1) | (3 << 3)));
		assertTrue(FirebirdRowPurgeSupport.firesOnDelete(((1 << 1) | (2 << 3) | (3 << 5)) - 1));
		assertFalse(FirebirdRowPurgeSupport.firesOnDelete(((1 << 1) | (2 << 3)) - 1));
		assertFalse(FirebirdRowPurgeSupport.firesOnDelete(8192));
	}

	@Test
	void classifiesTheFailures() {
		FirebirdRowPurgeSupport support = new FirebirdRowPurgeSupport(DialectHolder.defaultDialect50, true);
		assertEquals(FailureKind.LOCK_TIMEOUT,
				support.classify(new SQLException("deadlock", "40001", FirebirdRowPurgeSupport.ISC_DEADLOCK)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("cancelled", "HY008", 335545129)));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("fk", "23000", 335544466)));
	}

	@Test
	void roundsTimeoutsUpToSeconds() {
		assertEquals(0, FirebirdMaintenanceSessionSupport.seconds(Duration.ZERO));
		assertEquals(1, FirebirdMaintenanceSessionSupport.seconds(Duration.ofMillis(1)));
		assertEquals(2, FirebirdMaintenanceSessionSupport.seconds(Duration.ofSeconds(2)));
	}
}
