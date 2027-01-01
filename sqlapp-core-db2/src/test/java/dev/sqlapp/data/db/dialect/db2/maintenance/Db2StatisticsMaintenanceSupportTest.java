/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.db2.maintenance.Db2StatisticsMaintenanceSupport.CatalogTable;
import dev.sqlapp.data.db.dialect.db2.maintenance.Db2StatisticsMaintenanceSupport.Counter;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMeasurement;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanItem.Action;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPlanner;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy.Sample;

class Db2StatisticsMaintenanceSupportTest {

	private static final LocalDateTime COLLECTED = LocalDateTime.of(2027, 1, 2, 3, 0);

	private final Db2StatisticsMaintenanceSupport support = new Db2StatisticsMaintenanceSupport();

	@Test
	void startsAtVersion115() {
		var resolver = DialectResolver.getInstance();
		assertNull(resolver.getDialect("DB2/LINUXX8664", 11, 1).createStatisticsMaintenanceSupport());
		assertInstanceOf(Db2StatisticsMaintenanceSupport.class,
				resolver.getDialect("DB2/LINUXX8664", 11, 5).createStatisticsMaintenanceSupport());
		assertInstanceOf(Db2StatisticsMaintenanceSupport.class,
				resolver.getDialect("DB2/LINUXX8664", 12, 1).createStatisticsMaintenanceSupport());
	}

	@Test
	void statements() {
		StatisticsMeasurement m = measure(table(1, 100, COLLECTED), counter(0));
		String start = "CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE \"APP\".\"o''t\" WITH DISTRIBUTION "
				+ "AND SAMPLED DETAILED INDEXES ALL ALLOW WRITE ACCESS";
		assertEquals(start + "')", support.update(m, Sample.DEFAULT));
		assertEquals(start + "')", support.update(m, Sample.FULLSCAN));
		assertEquals(start + " TABLESAMPLE BERNOULLI(20)')", support.update(m, Sample.percent(20)));
		assertNotNull(support.sampleProblem(Sample.RESAMPLE));
		assertNull(support.sampleProblem(Sample.percent(5)));
	}

	@Test
	void tablesAreOpenedWithAMinimalSample() {
		assertEquals("SELECT COUNT(*) FROM \"APP\".\"o't\" TABLESAMPLE SYSTEM(0.0001) WITH UR",
				Db2StatisticsMaintenanceSupport.openSql(table(3, 100, COLLECTED)));
	}

	@Test
	void modificationsOfAllDataPartitionsAreAdded() {
		StatisticsMeasurement m = measure(table(2, 5000, COLLECTED), counter(700, 800));
		assertEquals(1500, m.modifications());
		assertEquals(5000, m.rows());
		assertEquals(-1, m.tableRows(), "inserts and deletes are counted together");
		assertEquals(Action.UPDATE, decide(m));
	}

	/** A missing data partition must not look unchanged. */
	@Test
	void aDataPartitionThatIsNotShownIsNotMeasured() {
		assertEquals(Action.INVALID, decide(measure(table(2, 5000, COLLECTED), counter(0))));
		assertEquals(Action.INVALID, decide(measure(table(1, 5000, COLLECTED), null)));
		assertEquals(Action.NONE, decide(measure(table(1, 5000, COLLECTED), counter(0))));
	}

	/** Db2 returns -1 after TRUNCATE and LOAD REPLACE, whatever the new number of rows. */
	@Test
	void replacedRowsAreStale() {
		StatisticsMeasurement m = measure(table(3, 10, COLLECTED), counter(5, -1, 7));
		assertEquals(-1, m.modifications());
		assertEquals(Action.UPDATE, decide(m));
	}

	@Test
	void neverCollected() {
		assertEquals(Action.NONE, decide(measure(table(1, -1, null), counter(0))), "empty");
		assertEquals(Action.UPDATE, decide(measure(table(1, -1, null), counter(3))));
		assertEquals(Action.UPDATE, decide(measure(table(1, -1, null), counter(-1))));
		// a detached data partition keeps its number of rows
		assertEquals(2500, measure(table(1, 2500, null), counter(2468)).tableRows());
	}

	@Test
	void externalTablesAreExcluded() {
		CatalogTable external = new CatalogTable(new TableIdentity(8, "APP", "EXT"), true, false, false, 1, -1, null,
				null);
		assertEquals(Action.EXCLUDED, decide(measure(external, null)));
	}

	private static Action decide(StatisticsMeasurement m) {
		return StatisticsPlanner.decide(new StatisticsPolicy("p"), m).action();
	}

	private static StatisticsMeasurement measure(CatalogTable table, Counter counter) {
		return Db2StatisticsMaintenanceSupport.measurement(table, counter, null);
	}

	private static CatalogTable table(int partitions, long cardinality, LocalDateTime at) {
		return new CatalogTable(new TableIdentity(7, "APP", "o't"), false, false, false, partitions, cardinality, at,
				at == null ? null : Duration.ofHours(1));
	}

	private static Counter counter(long... modifications) {
		Counter counter = new Counter();
		for (int i = 0; i < modifications.length; i++) {
			counter.add(i, modifications[i]);
		}
		return counter;
	}
}
