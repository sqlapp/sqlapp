/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.maintenance;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.db2.maintenance.Db2IndexMaintenanceSupport.Numbers;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexPlanner;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

class Db2IndexMaintenanceSupportTest {

	@Test
	void startsAtVersion115() {
		var resolver = DialectResolver.getInstance();
		assertNull(resolver.getDialect("DB2/LINUXX8664", 11, 1).createIndexMaintenanceSupport());
		assertInstanceOf(Db2IndexMaintenanceSupport.class,
				resolver.getDialect("DB2/LINUXX8664", 11, 5).createIndexMaintenanceSupport());
		assertInstanceOf(Db2IndexMaintenanceSupport.class,
				resolver.getDialect("DB2/LINUXX8664", 12, 1).createIndexMaintenanceSupport());
	}

	/** Values that REORGCHK_IX_STATS returned on Db2 11.5.8. */
	@ParameterizedTest
	@CsvSource({
			// random inserts: page splits leave space, which is normal
			"72, false, 0, 0, 0",
			// three of four rows deleted
			"28, true, 75, 0, 75", "62, false, 15, 70, 70",
			// emptied before, then cleaned up
			"24, true, 0, 0, 76",
			// small index: F5 above 100 or unknown
			"114, false, 0, 0, 0", "-1, false, 0, 0, 0" })
	void fragmentationIsTheWorstOfTheReorgchkNumbers(int spaceUsed, boolean sparse, int deleted, int empty,
			double expected) {
		assertEquals(expected,
				Db2IndexMaintenanceSupport.fragmentation(new Numbers(1000, spaceUsed, sparse, deleted, empty)));
	}

	@Test
	void specialIndexesAreNotMaintained() {
		assertEquals(IndexKind.NONCLUSTERED, Db2IndexMaintenanceSupport.kind("REG ", null, "R", null));
		assertEquals(IndexKind.CLUSTERED, Db2IndexMaintenanceSupport.kind("CLUS", null, "R", null));
		assertEquals(IndexKind.XML, Db2IndexMaintenanceSupport.kind("XVIL", null, "R", null));
		assertEquals(IndexKind.OTHER, Db2IndexMaintenanceSupport.kind("REG ", null, "R", "Y"));
		assertEquals(IndexKind.OTHER, Db2IndexMaintenanceSupport.kind("REG ", "DB2GSE", "R", null));
		assertEquals(IndexKind.OTHER, Db2IndexMaintenanceSupport.kind("DIM ", null, "R", null));
		assertEquals(IndexKind.COLUMNSTORE, Db2IndexMaintenanceSupport.kind("REG ", null, "C", null));
	}

	@Test
	void theProcedureReadsOneTableOrItsSchema() {
		assertArrayEquals(new String[] { "T", "ALL" }, Db2IndexMaintenanceSupport.scope(null));
		assertArrayEquals(new String[] { "T", "\"my s\".\"a.b\"" },
				Db2IndexMaintenanceSupport.scope(new TableIdentity(1, "my s", "a.b")));
		assertArrayEquals(new String[] { "S", "\"my s\"" },
				Db2IndexMaintenanceSupport.scope(new TableIdentity(1, "my s", "a\"b")));
		assertArrayEquals(new String[] { "T", "ALL" },
				Db2IndexMaintenanceSupport.scope(new TableIdentity(1, "my\"s", "a")));
	}

	@Test
	void commandsAreStringLiterals() {
		assertEquals("CALL SYSPROC.ADMIN_CMD('X \"O''Neil\"')", Db2IndexMaintenanceSupport
				.adminCmd("X " + Db2IndexMaintenanceSupport.quote("O'Neil")));
	}

	@Test
	void sqlServerOptionsAreErrors() {
		IndexEnvironment environment = Db2IndexMaintenanceSupport.environment(12);
		assertTrue(environment.online() && environment.reorganize() && !environment.resumable());
		assertEquals("rebuild.maxDop: not available on Db2",
				IndexPlanner.invalidSettings(new IndexPolicy("p", null, null, 1000, 10, 30, null,
						new IndexPolicy.Rebuild(null, null, null, 4, false, null), null), environment));
	}
}
