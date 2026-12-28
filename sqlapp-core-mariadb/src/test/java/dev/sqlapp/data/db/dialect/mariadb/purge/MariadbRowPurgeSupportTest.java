package dev.sqlapp.data.db.dialect.mariadb.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport.FailureKind;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;

/**
 * Version boundaries and the differences from MySQL of row purge on MariaDB,
 * without a database.
 */
class MariadbRowPurgeSupportTest {

	@Test
	void dialectsFrom105CreateRowPurge() {
		Dialect d104 = DialectResolver.getInstance().getDialect("MariaDB", 10, 4, 34);
		assertNull(d104.createRowPurgeSupport());
		for (int[] ver : new int[][] { { 10, 5, 29 }, { 10, 6, 20 }, { 10, 11, 8 }, { 11, 4, 5 }, { 12, 1, 0 } }) {
			Dialect d = DialectResolver.getInstance().getDialect("MariaDB", ver[0], ver[1], ver[2]);
			assertInstanceOf(MariadbRowPurgeSupport.class, d.createRowPurgeSupport());
			assertInstanceOf(MariadbRowPurgeSessionSupport.class, d.createMaintenanceSessionSupport());
		}
	}

	@Test
	void systemVersionedTablesAndSequencesAreUnsupported() {
		MariadbRowPurgeSupport support = new MariadbRowPurgeSupport(
				DialectResolver.getInstance().getDialect("MariaDB", 10, 11, 8));
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind("SYSTEM VERSIONED", "InnoDB", "", issues));
		assertEquals(RowPurgeTableMetadata.Kind.UNSUPPORTED, support.kind("SEQUENCE", "InnoDB", "", issues));
		assertEquals(RowPurgeTableMetadata.Kind.REGULAR, support.kind("BASE TABLE", "InnoDB", "", issues));
		assertEquals(2, issues.size());
		assertEquals("mariadb-delete-limit", support.strategy().id());
	}

	@Test
	void maxStatementTimeIsAStatementTimeout() {
		MariadbRowPurgeSupport support = new MariadbRowPurgeSupport(
				DialectResolver.getInstance().getDialect("MariaDB", 10, 11, 8));
		assertEquals(FailureKind.STATEMENT_TIMEOUT, support.classify(new SQLException("timeout", "70100", 1969)));
		assertEquals(FailureKind.LOCK_TIMEOUT, support.classify(new SQLException("wait", "HY000", 1205)));
	}
}
