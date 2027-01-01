/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMeasurement;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy.Sample;

class PostgresStatisticsMaintenanceSupportTest {

	private final PostgresStatisticsMaintenanceSupport support = new PostgresStatisticsMaintenanceSupport();

	private static StatisticsMeasurement table(String name, long rootId, int id) {
		return new StatisticsMeasurement("app", name, rootId, null, id, 10, null, null, null, null, false, null, null);
	}

	@Test
	void everyVersionFrom10HasStatisticsMaintenance() {
		for (int version : new int[] { 10, 13, 14, 18 }) {
			assertNotNull(DialectResolver.getInstance().getDialect("PostgreSQL", version, 0)
					.createStatisticsMaintenanceSupport());
		}
		assertNull(DialectResolver.getInstance().getDialect("PostgreSQL", 9, 6).createStatisticsMaintenanceSupport());
	}

	@Test
	void analyzesTheWholeTable() {
		StatisticsMeasurement table = table("or\"ders", 1, 1);
		assertEquals("app.or\"ders", table.key());
		assertEquals("ANALYZE \"app\".\"or\"\"ders\"", support.update(table, Sample.DEFAULT));
	}

	@Test
	void thePartitionedTableCoversItsPartitionsOnly() {
		StatisticsMeasurement parent = table("sales", 1, 1);
		StatisticsMeasurement partition = table("sales_1", 1, 2);
		assertTrue(support.covers(parent, partition));
		assertFalse(support.covers(partition, parent));
		assertFalse(support.covers(partition, table("sales_2", 1, 3)));
		assertFalse(support.covers(parent, table("orders", 4, 4)));
	}

	@Test
	void aSampleAndAPartitionedTableBefore14AreExplained() {
		assertNull(support.sampleProblem(Sample.DEFAULT));
		for (Sample sample : new Sample[] { Sample.FULLSCAN, Sample.RESAMPLE, Sample.percent(20) }) {
			assertTrue(support.sampleProblem(sample).contains("default_statistics_target"));
		}
		assertNull(PostgresStatisticsMaintenanceSupport.partitionedExclusion(14));
		assertTrue(PostgresStatisticsMaintenanceSupport.partitionedExclusion(13).contains("PostgreSQL 13"));
	}
}
