/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.oracle.maintenance.OracleStatisticsMaintenanceSupport.Change;
import dev.sqlapp.data.db.dialect.oracle.maintenance.OracleStatisticsMaintenanceSupport.Gathered;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMeasurement;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy.Sample;

class OracleStatisticsMaintenanceSupportTest {

	private static final LocalDateTime GATHERED = LocalDateTime.of(2027, 1, 2, 3, 0);
	private static final TableIdentity TABLE = new TableIdentity(7, "APP", "o't");

	private final OracleStatisticsMaintenanceSupport support = new OracleStatisticsMaintenanceSupport();

	@Test
	void startsAtVersion18() {
		var resolver = DialectResolver.getInstance();
		assertNull(resolver.getDialect("Oracle", 12, 1, 0).createStatisticsMaintenanceSupport());
		for (int major : new int[] { 18, 19, 21, 23 }) {
			assertInstanceOf(OracleStatisticsMaintenanceSupport.class,
					resolver.getDialect("Oracle", major, 0, 0).createStatisticsMaintenanceSupport());
		}
	}

	@Test
	void statements() {
		StatisticsMeasurement table = measure(null, 100L, GATHERED, false);
		StatisticsMeasurement partition = measure("P1", 100L, GATHERED, false);
		String start = "BEGIN DBMS_STATS.GATHER_TABLE_STATS(ownname => '\"APP\"', tabname => '\"o''t\"'";
		assertEquals(start + "); END;", support.update(table, Sample.DEFAULT));
		assertEquals(start + ", estimate_percent => 100); END;", support.update(table, Sample.FULLSCAN));
		assertEquals(start + ", partname => '\"P1\"', granularity => 'PARTITION', estimate_percent => 20); END;",
				support.update(partition, Sample.percent(20)));
		assertNotNull(support.sampleProblem(Sample.RESAMPLE));
		assertNull(support.sampleProblem(Sample.percent(5)));
		assertTrue(support.covers(table, partition));
		assertFalse(support.covers(partition, table));
	}

	/** Before the counts are written to the dictionary, only the lowest level has them. */
	@Test
	void modificationsOfTheTableIncludeThoseOfItsPartitions() {
		List<Change> memory = List.of(new Change("P1", "S1", 300, 0, 0, null), new Change("P1", "S2", 200, 10, 0, null),
				new Change("P2", null, 0, 0, 40, null));
		assertEquals(550, OracleStatisticsMaintenanceSupport.change(memory, null, GATHERED).total());
		assertEquals(510, OracleStatisticsMaintenanceSupport.change(memory, "P1", GATHERED).total());
		List<Change> written = List.of(new Change(null, null, 500, 0, 0, GATHERED.plusHours(1)),
				new Change("P1", null, 500, 0, 0, GATHERED.plusHours(1)),
				new Change("P1", "S1", 500, 0, 0, GATHERED.plusHours(1)));
		assertEquals(500, OracleStatisticsMaintenanceSupport.change(written, null, GATHERED).total());
	}

	/** A partition with locked statistics keeps its counts when the table is gathered. */
	@Test
	void oldModificationsOfAPartitionDoNotKeepTheTableStale() {
		List<Change> old = List.of(new Change("P1", null, 5000, 0, 0, GATHERED.minusMinutes(1)));
		assertEquals(0, OracleStatisticsMaintenanceSupport.change(old, null, GATHERED).total());
		assertEquals(5000, OracleStatisticsMaintenanceSupport.change(old, "P1", null).total());
	}

	@Test
	void rows() {
		assertEquals(130, measure(null, 100L, GATHERED, true, new Change(null, null, 50, 7, 20, null)).tableRows());
		assertEquals(77, measure(null, 100L, GATHERED, true, new Change(null, null, 50, 7, 20, null)).modifications());
		assertEquals(0, measure(null, null, null, false).tableRows(), "no segment");
		assertEquals(-1, measure(null, null, null, true).tableRows(), "statistics were deleted");
		assertEquals(50, measure(null, null, null, true, new Change(null, null, 50, 0, 0, null)).tableRows());
	}

	@Test
	void exclusions() {
		assertNull(OracleStatisticsMaintenanceSupport.exclusion(false, null, false));
		assertNull(OracleStatisticsMaintenanceSupport.exclusion(false, "AUTO", true));
		assertNull(OracleStatisticsMaintenanceSupport.exclusion(false, "GLOBAL", false));
		assertNotNull(OracleStatisticsMaintenanceSupport.exclusion(false, "GLOBAL", true));
		assertNotNull(OracleStatisticsMaintenanceSupport.exclusion(false, "PARTITION", false));
		assertNotNull(OracleStatisticsMaintenanceSupport.exclusion(true, "AUTO", false));
	}

	private static StatisticsMeasurement measure(String partition, Long rows, LocalDateTime at, boolean segment,
			Change... changes) {
		return OracleStatisticsMaintenanceSupport.measurement(TABLE,
				new Gathered(partition, 0, rows, at, at == null ? null : Duration.ofHours(1), segment, false),
				List.of(changes), null, null);
	}
}
