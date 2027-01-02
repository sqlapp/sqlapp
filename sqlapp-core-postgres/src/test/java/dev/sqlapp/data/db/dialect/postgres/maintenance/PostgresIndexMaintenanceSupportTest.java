/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.index.IndexEnvironment;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPlanner;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy.Online;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy.Rebuild;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;

class PostgresIndexMaintenanceSupportTest {

	private static final IndexEnvironment V11 = PostgresIndexMaintenanceSupport.environment("PostgreSQL", 11);
	private static final IndexEnvironment V12 = PostgresIndexMaintenanceSupport.environment("PostgreSQL", 12);

	private static IndexMeasurement index(double fragmentation) {
		return new IndexMeasurement("app", "orders", 100, "ix\"a", 7, IndexKind.NONCLUSTERED, 1, 1, true, fragmentation,
				5000, 60d, 1, false, false, true, false, false, false, null, null);
	}

	private static IndexPolicy policy(Rebuild rebuild) {
		return new IndexPolicy("p", List.of(), List.of(), 1000, 10, 30, null, rebuild, null);
	}

	@Test
	void rebuildsConcurrentlyFromVersion12() {
		IndexPlanItem item = IndexPlanner.decide(new IndexPolicy("p"), V12, index(30));
		assertEquals(Action.REBUILD, item.action());
		assertTrue(item.online());
		assertFalse(item.resumable());
		assertEquals("REINDEX INDEX CONCURRENTLY \"app\".\"ix\"\"a\"",
				new PostgresIndexMaintenanceSupport("PostgreSQL").rebuild(item, Rebuild.DEFAULT, 1));
	}

	@Test
	void version11NeverBlocksWithoutBeingAsked() {
		IndexPlanItem item = IndexPlanner.decide(new IndexPolicy("p"), V11, index(50));
		assertEquals(Action.SKIPPED, item.action());
		assertTrue(item.reasons().getFirst().contains("has no online rebuild"), item.reasons().toString());
		IndexPlanItem offline = IndexPlanner.decide(policy(new Rebuild(Online.OFF, null, null, null, false, null)), V11,
				index(50));
		assertTrue(offline.offlineRebuild());
		assertEquals("REINDEX INDEX \"app\".\"ix\"\"a\"",
				new PostgresIndexMaintenanceSupport("PostgreSQL").rebuild(offline, Rebuild.DEFAULT, 1));
	}

	@Test
	void theReorganizeRangeIsSkippedWithAReason() {
		IndexPlanItem item = IndexPlanner.decide(new IndexPolicy("p"), V12, index(29.9));
		assertEquals(Action.SKIPPED, item.action());
		assertTrue(item.reasons().getFirst().contains("no REORGANIZE"));
	}

	@Test
	void settingsOfOtherDatabasesAreErrors() {
		IndexPolicyResult result = IndexPlanner.plan(policy(new Rebuild(null, null, null, 4, true, null)), V12,
				List.of(), List.of(index(50)), List.of());
		assertEquals(IndexPolicyResult.Status.VALIDATION_FAILED, result.status());
		assertEquals("rebuild.maxDop, rebuild.sortInTempdb: not available on PostgreSQL",
				result.items().getFirst().reasons().getFirst());
	}

	@Test
	void onlyPostgresItselfSupportsIt() {
		var resolver = DialectResolver.getInstance();
		assertNotNull(resolver.getDialect("PostgreSQL", 10, 0, null).createIndexMaintenanceSupport());
		assertNotNull(resolver.getDialect("PostgreSQL", 18, 0, null).createIndexMaintenanceSupport());
		assertNull(resolver.getDialect("PostgreSQL", 9, 6, null).createIndexMaintenanceSupport());
	}
}
