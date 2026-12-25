/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sqlserver.SqlServer2000;
import dev.sqlapp.data.db.dialect.sqlserver.SqlServer2005;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

class SqlServerIndexMaintenanceSupportTest {

	static IndexMeasurement index(int partition, int partitions) {
		return new IndexMeasurement("dbo", "order]s", 100, "ix_orders", 2, IndexKind.NONCLUSTERED, partition,
				partitions, true, 50, 5000, null, 1, false, false, true, false, false, false, null, null);
	}

	static SqlServerIndexMaintenanceSupport support(IndexEnvironment environment) throws ReflectiveOperationException {
		SqlServerIndexMaintenanceSupport support = new SqlServerIndexMaintenanceSupport();
		Field field = SqlServerIndexMaintenanceSupport.class.getDeclaredField("environment");
		field.setAccessible(true);
		field.set(support, environment);
		return support;
	}

	@Test
	void environmentByEditionAndVersion() {
		IndexEnvironment standard2016 = SqlServerIndexMaintenanceSupport.environment(2, "13.0.4001.0");
		assertFalse(standard2016.online());
		assertEquals(13, standard2016.majorVersion());

		IndexEnvironment enterprise2008 = SqlServerIndexMaintenanceSupport.environment(3, "10.0.6000.29");
		assertTrue(enterprise2008.online());
		assertFalse(enterprise2008.onlineMaxLob());
		assertFalse(enterprise2008.onlineSinglePartition());
		assertFalse(enterprise2008.resumable());

		IndexEnvironment enterprise2012 = SqlServerIndexMaintenanceSupport.environment(3, "11.0.7001.0");
		assertTrue(enterprise2012.onlineMaxLob());
		assertFalse(enterprise2012.onlineSinglePartition());

		IndexEnvironment enterprise2014 = SqlServerIndexMaintenanceSupport.environment(3, "12.0.6024.0");
		assertTrue(enterprise2014.onlineSinglePartition());
		assertTrue(enterprise2014.waitAtLowPriority());
		assertFalse(enterprise2014.resumable());

		assertTrue(SqlServerIndexMaintenanceSupport.environment(3, "14.0.1000.169").resumable());

		// Azure SQL reports 12.x and has every feature
		IndexEnvironment azure = SqlServerIndexMaintenanceSupport.environment(5, "12.0.2000.8");
		assertTrue(azure.online());
		assertTrue(azure.resumable());
		assertEquals("Azure SQL", azure.product());
	}

	@Test
	void reorganizeQuotesNamesAndNamesThePartition() throws ReflectiveOperationException {
		SqlServerIndexMaintenanceSupport support = support(SqlServerIndexMaintenanceSupport.environment(3, "16.0"));
		assertEquals("ALTER INDEX [ix_orders] ON [dbo].[order]]s] REORGANIZE", support.reorganize(index(1, 1)));
		assertEquals("ALTER INDEX [ix_orders] ON [dbo].[order]]s] REORGANIZE PARTITION = 3",
				support.reorganize(index(3, 12)));
	}

	@Test
	void resumableOnlineRebuild() throws ReflectiveOperationException {
		SqlServerIndexMaintenanceSupport support = support(SqlServerIndexMaintenanceSupport.environment(3, "16.0"));
		IndexPolicy.Rebuild settings = new IndexPolicy.Rebuild(null, null, null, 4, false,
				new IndexPolicy.LowPriority(Duration.ofMinutes(5), IndexPolicy.AbortAfterWait.SELF));
		IndexPlanItem item = new IndexPlanItem(index(3, 12), Action.REBUILD, true, true, null, null, List.of());
		assertEquals("ALTER INDEX [ix_orders] ON [dbo].[order]]s] REBUILD PARTITION = 3 WITH (ONLINE = ON "
				+ "(WAIT_AT_LOW_PRIORITY (MAX_DURATION = 5 MINUTES, ABORT_AFTER_WAIT = SELF)), RESUMABLE = ON, "
				+ "MAX_DURATION = 25 MINUTES, MAXDOP = 4)", support.rebuild(item, settings, 25));
	}

	@Test
	void offlineRebuildLeavesTheOnlineOptionOut() throws ReflectiveOperationException {
		// before 2014 a single partition rebuild does not accept ONLINE
		SqlServerIndexMaintenanceSupport support = support(SqlServerIndexMaintenanceSupport.environment(2, "11.0"));
		IndexPlanItem item = new IndexPlanItem(index(3, 12), Action.REBUILD, false, false, null, null, List.of());
		assertEquals("ALTER INDEX [ix_orders] ON [dbo].[order]]s] REBUILD PARTITION = 3",
				support.rebuild(item, IndexPolicy.Rebuild.DEFAULT, 60));
		IndexPolicy.Rebuild sort = new IndexPolicy.Rebuild(IndexPolicy.Online.OFF, null, IndexPolicy.Resumable.OFF,
				null, true, null);
		assertEquals("ALTER INDEX [ix_orders] ON [dbo].[order]]s] REBUILD WITH (SORT_IN_TEMPDB = ON)",
				support.rebuild(new IndexPlanItem(index(1, 1), Action.REBUILD, false, false, null, null, List.of()),
						sort, 60));
	}

	@Test
	void lowPriorityIsLeftOutBefore2014() throws ReflectiveOperationException {
		SqlServerIndexMaintenanceSupport support = support(SqlServerIndexMaintenanceSupport.environment(3, "11.0"));
		IndexPolicy.Rebuild settings = new IndexPolicy.Rebuild(null, null, null, null, false,
				new IndexPolicy.LowPriority(Duration.ofMinutes(5), null));
		assertEquals("ALTER INDEX [ix_orders] ON [dbo].[order]]s] REBUILD WITH (ONLINE = ON)", support.rebuild(
				new IndexPlanItem(index(1, 1), Action.REBUILD, true, false, null, null, List.of()), settings, 60));
	}

	@Test
	void resumeAndAbort() throws ReflectiveOperationException {
		SqlServerIndexMaintenanceSupport support = support(SqlServerIndexMaintenanceSupport.environment(3, "16.0"));
		assertEquals("ALTER INDEX [ix_orders] ON [dbo].[order]]s] RESUME WITH (MAX_DURATION = 30 MINUTES)",
				support.resume(index(1, 1), 30));
		assertEquals("ALTER INDEX [ix_orders] ON [dbo].[order]]s] ABORT", support.abort(index(1, 1)));
	}

	@Test
	void measureIsOneStatementWithVersionSpecificColumns() throws ReflectiveOperationException {
		String sql2022 = support(SqlServerIndexMaintenanceSupport.environment(3, "16.0"))
				.measureSql(List.of(1L, 2L), IndexPolicy.ScanMode.LIMITED);
		assertTrue(sql2022.contains("t.object_id IN (1, 2)"), sql2022);
		assertTrue(sql2022.contains("'LIMITED'"));
		assertTrue(sql2022.contains("x.index_level = 0 AND x.alloc_unit_type_desc = 'IN_ROW_DATA'"));
		assertTrue(sql2022.contains("sys.index_resumable_operations"));
		assertTrue(sql2022.contains("t.is_memory_optimized"));

		String sql2008 = support(SqlServerIndexMaintenanceSupport.environment(3, "10.0"))
				.measureSql(List.of(1L), IndexPolicy.ScanMode.SAMPLED);
		assertFalse(sql2008.contains("sys.index_resumable_operations"));
		assertFalse(sql2008.contains("is_memory_optimized"));
		assertTrue(sql2008.contains("'SAMPLED'"));
	}

	@Test
	void dialectsFrom2005HaveIndexMaintenance() {
		DialectResolver resolver = DialectResolver.getInstance();
		Dialect sql2000 = resolver.getDialect("Microsoft SQL Server", 8, 0, 0);
		assertTrue(sql2000 instanceof SqlServer2000 && !(sql2000 instanceof SqlServer2005), sql2000.toString());
		assertNull(sql2000.createIndexMaintenanceSupport());
		for (Dialect dialect : List.of(resolver.getDialect("Microsoft SQL Server", 9, 0, 0),
				resolver.getDialect("Microsoft SQL Server", 16, 0, 0))) {
			assertNotNull(dialect.createIndexMaintenanceSupport(), dialect.toString());
			assertTrue(dialect.createMaintenanceSessionSupport() instanceof SqlServerMaintenanceSessionSupport);
		}
	}
}
