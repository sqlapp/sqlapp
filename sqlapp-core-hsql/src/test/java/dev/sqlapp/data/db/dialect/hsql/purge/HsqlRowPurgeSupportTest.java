/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.hsql.DialectHolder;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;

class HsqlRowPurgeSupportTest {

	@Test
	void hsqldb24AndLaterPurgeRows() {
		assertNull(DialectHolder.defaultDialect2_3_4.createRowPurgeSupport());
		assertTrue(DialectHolder.defaultDialect2_4_0.createRowPurgeSupport() instanceof HsqlRowPurgeSupport);
		assertTrue(DialectHolder.defaultDialect2_4_0
				.createMaintenanceSessionSupport() instanceof HsqlMaintenanceSessionSupport);
		assertTrue(DialectHolder.defaultDialect2_4_0.createRowPurgeSupport().isInJvmRunLock());
	}

	@Test
	void classifiesTheFailures() {
		HsqlRowPurgeSupport support = new HsqlRowPurgeSupport(DialectHolder.defaultDialect2_4_0);
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLTimeoutException("timeout")));
		assertEquals(FailureKind.CONSTRAINT,
				support.classify(new SQLException("integrity constraint violation", "23503", -177)));
		assertEquals(FailureKind.DEADLOCK, support.classify(new SQLException("serialization", "40001", -4861)));
	}

	@Test
	void roundsTheQueryTimeoutUpToSeconds() {
		HsqlMaintenanceSessionSupport session = new HsqlMaintenanceSessionSupport();
		assertEquals(0, session.queryTimeoutSeconds(Duration.ZERO));
		assertEquals(2, session.queryTimeoutSeconds(Duration.ofMillis(1500)));
	}
}
