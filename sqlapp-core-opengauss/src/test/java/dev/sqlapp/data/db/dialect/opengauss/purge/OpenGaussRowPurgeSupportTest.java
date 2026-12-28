/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.time.Duration;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.opengauss.OpenGauss;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussA;
import dev.sqlapp.data.db.dialect.opengauss.OpenGaussB;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;

/**
 * The catalog differences, settings and failure classification of row purge on
 * openGauss, without a database. The behavior on a database is checked by
 * {@code OpenGaussRowPurgeTest} in {@code sqlapp-core-dialect-test}.
 */
class OpenGaussRowPurgeSupportTest {

	private final OpenGaussRowPurgeSupport support = new OpenGaussRowPurgeSupport(new OpenGauss(7, 0, 0));

	@Test
	void everyModeHasRowPurgeAndNoPartitionMaintenance() {
		for (OpenGauss dialect : new OpenGauss[] { new OpenGauss(5, 0, 0), new OpenGaussA(7, 0, 0),
				new OpenGaussB(7, 0, 0) }) {
			assertInstanceOf(OpenGaussRowPurgeSupport.class, dialect.createRowPurgeSupport());
			assertInstanceOf(OpenGaussMaintenanceSessionSupport.class, dialect.createMaintenanceSessionSupport());
			assertNull(dialect.createPartitionApplySupport());
		}
	}

	/** openGauss has neither {@code ROWS FROM} nor {@code pg_index.indislive}. */
	@Test
	void theCatalogQueriesUseWhatOpenGaussHas() {
		assertFalse(support.targets().contains("ROWS FROM"), support.targets());
		assertTrue(support.targets().contains("unnest(?::text[]) AS s"), support.targets());
		assertFalse(support.rangeIndexCondition().contains("indislive"), support.rangeIndexCondition());
		assertTrue(support.rangeIndexCondition().contains("'ubtree'"), support.rangeIndexCondition());
		assertTrue(support.relkindColumn().contains("c.parttype IN ('p', 's') THEN 'p'"), support.relkindColumn());
	}

	@Test
	void timeoutsAreWholePositiveMilliseconds() {
		assertEquals(1500, OpenGaussMaintenanceSessionSupport.millis(Duration.ofMillis(1500)));
		assertEquals(2, OpenGaussMaintenanceSessionSupport.millis(Duration.ofNanos(1_000_001)));
		assertThrows(IllegalArgumentException.class, () -> OpenGaussMaintenanceSessionSupport.millis(Duration.ZERO));
		assertEquals("lockwait_timeout", OpenGaussMaintenanceSessionSupport.SETTINGS.get(0));
		assertTrue(OpenGaussMaintenanceSessionSupport.SETTINGS.contains("update_lockwait_timeout"));
	}

	@Test
	void classifiesLockWaitTimeoutsAndOtherFailures() {
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("Lock wait timeout", "YY003")));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("cancel", "57014")));
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("deadlock", "40P01")));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("fk", "23503")));
	}
}
