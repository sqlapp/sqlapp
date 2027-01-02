/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.oracle.maintenance.OracleIndexMaintenanceSupport.Size;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPlanner;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

class OracleIndexMaintenanceSupportTest {

	@Test
	void startsAtVersion18() {
		var resolver = DialectResolver.getInstance();
		assertNull(resolver.getDialect("Oracle", 12, 1, 0).createIndexMaintenanceSupport());
		for (int major : new int[] { 18, 19, 21, 23 }) {
			assertInstanceOf(OracleIndexMaintenanceSupport.class,
					resolver.getDialect("Oracle", major, 0, 0).createIndexMaintenanceSupport());
		}
	}

	/**
	 * Indexes of 60000 rows on Oracle 23.26, before and after three of four rows were
	 * deleted; the density is the one of {@code ANALYZE INDEX ... VALIDATE STRUCTURE}.
	 */
	@ParameterizedTest
	@CsvSource({
			// sequential, key of 13 bytes
			"60000, 200, 13, 89.4, 0", "15000, 200, 13, 22.3, 75",
			// random, key of 33 bytes: block splits leave space, which is normal
			"60000, 490, 33, 67.4, 0", "15000, 490, 33, 16.8, 81", "15000, 93, 33, 88.7, 0" })
	void theEstimateMatchesTheMeasuredStructure(long rows, long blocks, double key, double density,
			double fragmentation) {
		Size size = new Size(rows, blocks, OracleIndexMaintenanceSupport.entryLength(key, false, false), 8192, 2, 10);
		assertEquals(density, size.density(), 1);
		assertEquals(fragmentation, size.fragmentation(), 1);
	}

	@Test
	void emptyAndUnknownSizes() {
		assertEquals(0, new Size(0, 0, 20, 8192, 2, 10).fragmentation());
		assertFalse(new Size(-1, -1, 20, 8192, 2, 10).known());
		// a high PCTFREE is not free space that a rebuild would save
		assertEquals(0, new Size(15000, 200, 24, 8192, 2, 75).fragmentation());
	}

	@Test
	void onlyBTreeIndexesAreMaintained() {
		assertEquals(IndexKind.NONCLUSTERED, OracleIndexMaintenanceSupport.kind("NORMAL/REV"));
		assertEquals(IndexKind.NONCLUSTERED, OracleIndexMaintenanceSupport.kind("FUNCTION-BASED NORMAL"));
		for (String type : new String[] { "BITMAP", "IOT - TOP", "DOMAIN", "CLUSTER", "VECTOR" }) {
			assertEquals(IndexKind.OTHER, OracleIndexMaintenanceSupport.kind(type));
		}
	}

	@Test
	void withoutOnlineBuildsARebuildBecomesCoalesce() {
		IndexMeasurement index = new IndexMeasurement("APP", "T", 1, "I", 2, IndexKind.NONCLUSTERED, 1, 1, true, 75,
				5000, 22d, 1, false, false, true, false, false, false, null, null);
		IndexPlanItem item = IndexPlanner.decide(new IndexPolicy("p"),
				OracleIndexMaintenanceSupport.environment(19, false), index);
		assertEquals(Action.REORGANIZE, item.action());
		IndexPlanItem online = IndexPlanner.decide(new IndexPolicy("p"),
				OracleIndexMaintenanceSupport.environment(19, true), index);
		assertEquals(Action.REBUILD, online.action());
		assertTrue(online.online());
		assertEquals("LOCK TABLE \"APP\".\"T\" IN SHARE MODE WAIT 2",
				OracleIndexMaintenanceSupport.shareLock(index, Duration.ofMillis(1500)));
	}
}
