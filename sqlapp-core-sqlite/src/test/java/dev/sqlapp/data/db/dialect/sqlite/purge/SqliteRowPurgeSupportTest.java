/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.time.Duration;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.sqlite.DialectHolder;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;

class SqliteRowPurgeSupportTest {

	@Test
	void sqlitePurgesRows() {
		assertTrue(DialectHolder.defaultDialect.createRowPurgeSupport() instanceof SqliteRowPurgeSupport);
		assertTrue(DialectHolder.defaultDialect
				.createMaintenanceSessionSupport() instanceof SqliteMaintenanceSessionSupport);
	}

	@Test
	void findsTheDeleteTriggers() {
		assertTrue(SqliteRowPurgeSupport.firesOnDelete("CREATE TRIGGER x AFTER DELETE ON t BEGIN SELECT 1; END"));
		assertTrue(SqliteRowPurgeSupport.firesOnDelete("create trigger x before delete\non \"t\" begin select 1; end"));
		assertFalse(SqliteRowPurgeSupport
				.firesOnDelete("CREATE TRIGGER x AFTER INSERT ON t BEGIN DELETE FROM a WHERE id = 1; END"));
		assertFalse(SqliteRowPurgeSupport.firesOnDelete(null));
	}

	/** The SQLite driver gives the extended result code; its low byte is the primary one. */
	@Test
	void classifiesTheResultCodes() {
		SqliteRowPurgeSupport support = new SqliteRowPurgeSupport(DialectHolder.defaultDialect);
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("busy", null, 5)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("locked", null, 6)));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("interrupt", null, 9)));
		assertEquals(FailureKind.CONSTRAINT, support.classify(new SQLException("foreign key", null, 787)));
		assertEquals(FailureKind.OTHER, support.classify(new SQLException("error", null, 1)));
	}

	@Test
	void theBusyTimeoutIsTheShorterTimeout() {
		assertEquals(2000, SqliteMaintenanceSessionSupport.shorter(
				SqliteMaintenanceSessionSupport.millis(Duration.ofSeconds(60)),
				SqliteMaintenanceSessionSupport.millis(Duration.ofSeconds(2))));
		assertEquals(3000, SqliteMaintenanceSessionSupport.shorter(0, 3000));
		assertEquals(0, SqliteMaintenanceSessionSupport.shorter(0, 0));
		assertEquals(0, new SqliteMaintenanceSessionSupport().queryTimeoutSeconds(Duration.ofSeconds(30)));
	}
}
