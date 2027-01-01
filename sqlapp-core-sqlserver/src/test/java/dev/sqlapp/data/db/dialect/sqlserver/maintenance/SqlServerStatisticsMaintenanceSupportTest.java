/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMeasurement;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy.Sample;

class SqlServerStatisticsMaintenanceSupportTest {

	private static Dialect dialect(int major, int minor) {
		return DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, minor);
	}

	private static SqlServerStatisticsMaintenanceSupport support() {
		return assertInstanceOf(SqlServerStatisticsMaintenanceSupport.class,
				dialect(16, 0).createStatisticsMaintenanceSupport());
	}

	@Test
	void versionsWithDmDbStatsProperties() {
		SqlServerStatisticsMaintenanceSupport support = support();
		for (String version : List.of("9.0.5000.0", "10.0.6000.29", "10.50.2500.0", "11.0.2100.60")) {
			assertNotNull(support.version(3, version), version);
		}
		for (String version : List.of("10.50.4000.0", "11.0.3000.0", "12.0.2000.8", "17.0.1000.7")) {
			assertNull(support.version(3, version), version);
		}
		assertNull(support.version(5, "12.0.2000.8"));
		assertNull(support.version(8, "12.0.2000.8"));
	}

	@Test
	void everyDialectFrom2005HasTheSupport() {
		assertNull(dialect(8, 0).createStatisticsMaintenanceSupport());
		for (int major : new int[] { 9, 10, 11, 12, 13, 14, 15, 16, 17 }) {
			assertNotNull(dialect(major, 0).createStatisticsMaintenanceSupport(), "version " + major);
		}
	}

	@Test
	void columnsOfLaterVersionsAreNotRead() {
		SqlServerStatisticsMaintenanceSupport support = support();
		support.version(3, "10.50.4000.0");
		String sql = support.measureSql(List.of(1L, 2L));
		assertFalse(sql.contains("st.is_temporary") || sql.contains("st.is_incremental")
				|| sql.contains("t.is_memory_optimized") || sql.contains("t.is_external"), sql);
		assertTrue(sql.contains("IN (1, 2)"), sql);
		support.version(3, "11.0.3000.0");
		sql = support.measureSql(List.of(1L));
		assertTrue(sql.contains("st.is_temporary") && !sql.contains("st.is_incremental"), sql);
		support.version(3, "12.0.2000.8");
		sql = support.measureSql(List.of(1L));
		assertTrue(sql.contains("st.is_incremental") && sql.contains("t.is_memory_optimized")
				&& !sql.contains("t.is_external"), sql);
		support.version(5, "12.0.2000.8");
		assertTrue(support.measureSql(List.of(1L)).contains("t.is_external"));
	}

	private static StatisticsMeasurement statistics(boolean autoUpdateDisabled) {
		return new StatisticsMeasurement("dbo", "order]s", 100, "ix]1", 2, 10, null, null, null, null,
				autoUpdateDisabled, null, null);
	}

	@Test
	void updateQuotesNamesAndKeepsNoRecompute() {
		SqlServerStatisticsMaintenanceSupport support = support();
		String update = "UPDATE STATISTICS [dbo].[order]]s] [ix]]1]";
		assertEquals(update, support.update(statistics(false), Sample.DEFAULT));
		assertEquals(update + " WITH FULLSCAN", support.update(statistics(false), Sample.FULLSCAN));
		assertEquals(update + " WITH SAMPLE 20 PERCENT", support.update(statistics(false), Sample.percent(20)));
		assertEquals(update + " WITH NORECOMPUTE", support.update(statistics(true), Sample.DEFAULT));
		assertEquals(update + " WITH RESAMPLE, NORECOMPUTE", support.update(statistics(true), Sample.RESAMPLE));
	}
}
