package dev.sqlapp.data.db.maintenance.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.index.IndexMeasurement.IndexKind;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem.Action;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy.Online;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy.OfflineFallback;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy.Rebuild;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy.Resumable;

class IndexPlannerTest {

	/** SQL Server 2022 Enterprise: every feature. */
	static final IndexEnvironment ENTERPRISE_2022 = new IndexEnvironment("SQL Server", 16, true, true, true, true,
			true);

	/** SQL Server 2022 Standard: no online rebuild. */
	static final IndexEnvironment STANDARD_2022 = new IndexEnvironment("SQL Server", 16, false, true, true, true, true);

	/**
	 * SQL Server 2012 Enterprise: online, no single partition online, no resumable.
	 */
	static final IndexEnvironment ENTERPRISE_2012 = new IndexEnvironment("SQL Server", 11, true, true, false, false,
			false);

	static IndexMeasurement index(double fragmentation, long pages) {
		return new IndexMeasurement("dbo", "orders", 100, "ix_orders", 2, IndexKind.NONCLUSTERED, 1, 1, true,
				fragmentation, pages, null, 1, false, false, true, false, false, false, null, null);
	}

	static IndexPolicy policy(Rebuild rebuild) {
		return new IndexPolicy("p", List.of(), List.of(), 1000, 10, 30, null, rebuild, null);
	}

	@Test
	void explicitRebuildDoesNotInventMeasurementsOrUseThresholds() {
		IndexPolicy policy = new IndexPolicy("p", List.of("app.orders"), IndexPolicy.Strategy.REBUILD);
		IndexMeasurement table = new IndexMeasurement("app", "orders", 1, null, 0, IndexKind.TABLE,
				1, 1, false, 0, 0, null, 1, false, false, false, false, false, false, null, null);
		IndexPlanItem item = IndexPlanner.decide(policy, ENTERPRISE_2022, table);
		assertEquals(Action.REBUILD, item.action());
		assertTrue(item.online());
		assertFalse(item.measurement().measured());
		assertEquals(Action.EXCLUDED, IndexPlanner.decide(new IndexPolicy("default"), ENTERPRISE_2022, table).action());
		assertEquals(Action.REBUILD, IndexPlanner.decide(policy, ENTERPRISE_2022, index(0, 1)).action());
		IndexMeasurement unmeasured = new IndexMeasurement("dbo", "t", 1, "ix", 2, IndexKind.NONCLUSTERED, 1, 1, false,
				0, 0, null, 1, false, false, true, false, false, false, null, null);
		assertEquals(Action.REBUILD, IndexPlanner.decide(policy, ENTERPRISE_2022, unmeasured).action());
		assertEquals(List.of("not measured"),
				IndexPlanner.decide(new IndexPolicy("default"), ENTERPRISE_2022, unmeasured).reasons());
		assertThrows(IllegalArgumentException.class,
				() -> new IndexPolicy("p", List.of(), IndexPolicy.Strategy.REBUILD));
		assertThrows(IllegalArgumentException.class,
				() -> new IndexPolicy("p", List.of("t"), List.of(), 1, 10, 30, null, null, null, IndexPolicy.Strategy.REBUILD));
	}

	@Test
	void thresholdsAreHalfOpen() {
		IndexPolicy policy = new IndexPolicy("p");
		assertEquals(Action.NONE, IndexPlanner.decide(policy, ENTERPRISE_2022, index(9.99, 5000)).action());
		assertEquals(Action.REORGANIZE, IndexPlanner.decide(policy, ENTERPRISE_2022, index(10, 5000)).action());
		assertEquals(Action.REORGANIZE, IndexPlanner.decide(policy, ENTERPRISE_2022, index(29.99, 5000)).action());
		IndexPlanItem rebuild = IndexPlanner.decide(policy, ENTERPRISE_2022, index(30, 5000));
		assertEquals(Action.REBUILD, rebuild.action());
		assertTrue(rebuild.online());
		assertTrue(rebuild.resumable());
	}

	@Test
	void smallIndexesAreNotMaintained() {
		IndexPolicy policy = new IndexPolicy("p");
		IndexPlanItem item = IndexPlanner.decide(policy, ENTERPRISE_2022, index(90, 999));
		assertEquals(Action.NONE, item.action());
		assertEquals("pageCount 999 < minPageCount 1000", item.rule());
		assertEquals(Action.REBUILD, IndexPlanner.decide(policy, ENTERPRISE_2022, index(90, 1000)).action());
	}

	@Test
	void indexesThatAreNotMaintainedAreExcludedWithAReason() {
		IndexPolicy policy = new IndexPolicy("p");
		IndexMeasurement base = index(90, 5000);
		IndexMeasurement heap = new IndexMeasurement("dbo", "orders", 100, null, 0, IndexKind.HEAP, 1, 1, false, 0, 0,
				null, 1, false, false, true, false, false, false, null, null);
		IndexMeasurement columnstore = new IndexMeasurement("dbo", "orders", 100, "cci", 1, IndexKind.COLUMNSTORE, 1, 1,
				false, 0, 0, null, 1, false, false, true, false, false, false, null, null);
		IndexMeasurement disabled = new IndexMeasurement("dbo", "orders", 100, "ix", 2, IndexKind.NONCLUSTERED, 1, 1,
				false, 0, 0, null, 1, true, false, true, false, false, false, null, null);
		IndexMeasurement memory = new IndexMeasurement("dbo", "orders", 100, "ix", 2, IndexKind.HASH, 1, 1, false, 0, 0,
				null, 1, false, false, true, true, false, false, null, null);
		for (IndexMeasurement m : List.of(heap, columnstore, disabled, memory)) {
			IndexPlanItem item = IndexPlanner.decide(policy, ENTERPRISE_2022, m);
			assertEquals(Action.EXCLUDED, item.action(), m.kind().name());
			assertEquals(1, item.reasons().size());
		}
		assertEquals(Action.REBUILD, IndexPlanner.decide(policy, ENTERPRISE_2022, base).action());
	}

	@Test
	void moreThanOneMeasurementRowIsInvalid() {
		IndexMeasurement twice = new IndexMeasurement("dbo", "orders", 100, "ix", 2, IndexKind.NONCLUSTERED, 1, 1, true,
				50, 5000, null, 2, false, false, true, false, false, false, null, null);
		IndexPolicyResult result = IndexPlanner.plan(new IndexPolicy("p"), ENTERPRISE_2022,
				List.of(new TableIdentity(100, "dbo", "orders")), List.of(twice), List.of());
		assertEquals(Action.INVALID, result.items().getFirst().action());
		assertEquals(IndexPolicyResult.Status.VALIDATION_FAILED, result.status());
		assertEquals(IndexPlanIssue.Code.DUPLICATE_MEASUREMENT, result.issues().getFirst().code());
	}

	@Test
	void requiredOnlineFallsBackToReorganizeWithoutOnlineRebuild() {
		IndexPlanItem item = IndexPlanner.decide(new IndexPolicy("p"), STANDARD_2022, index(50, 5000));
		assertEquals(Action.REORGANIZE, item.action());
		assertTrue(item.reasons().getFirst().contains("no online rebuild"), item.reasons().toString());

		IndexPlanItem skipped = IndexPlanner.decide(
				policy(new Rebuild(Online.REQUIRED, OfflineFallback.SKIP, null, null, false, null)), STANDARD_2022,
				index(50, 5000));
		assertEquals(Action.SKIPPED, skipped.action());
	}

	@Test
	void preferredOnlineIsAnOfflineRebuildWithAFallback() {
		IndexPlanItem item = IndexPlanner.decide(policy(new Rebuild(Online.PREFERRED, null, null, null, false, null)),
				STANDARD_2022, index(50, 5000));
		assertEquals(Action.REBUILD, item.action());
		assertFalse(item.online());
		assertFalse(item.resumable());
		assertTrue(item.offlineRebuild());
		assertEquals(Action.REORGANIZE, item.fallback());
	}

	@Test
	void onlineOffIsOfflineWithoutFallback() {
		IndexPlanItem item = IndexPlanner.decide(
				policy(new Rebuild(Online.OFF, null, Resumable.OFF, null, false, null)), ENTERPRISE_2022,
				index(50, 5000));
		assertEquals(Action.REBUILD, item.action());
		assertTrue(item.offlineRebuild());
		assertNull(item.fallback());
	}

	@Test
	void reorganizeWithoutPageLocksBecomesAnOnlineRebuildOrIsSkipped() {
		IndexMeasurement noPageLocks = new IndexMeasurement("dbo", "orders", 100, "ix", 2, IndexKind.NONCLUSTERED, 1, 1,
				true, 20, 5000, null, 1, false, false, false, false, false, false, null, null);
		IndexPlanItem online = IndexPlanner.decide(new IndexPolicy("p"), ENTERPRISE_2022, noPageLocks);
		assertEquals(Action.REBUILD, online.action());
		assertTrue(online.online());
		IndexPlanItem skipped = IndexPlanner.decide(new IndexPolicy("p"), STANDARD_2022, noPageLocks);
		assertEquals(Action.SKIPPED, skipped.action());
	}

	@Test
	void versionBoundariesOfOnlineAndResumableRebuilds() {
		// 2012: online, but not resumable
		IndexPlanItem item2012 = IndexPlanner.decide(new IndexPolicy("p"), ENTERPRISE_2012, index(50, 5000));
		assertEquals(Action.REBUILD, item2012.action());
		assertTrue(item2012.online());
		assertFalse(item2012.resumable());
		// 2012: one partition cannot be rebuilt online
		IndexMeasurement partition = new IndexMeasurement("dbo", "orders", 100, "ix", 2, IndexKind.NONCLUSTERED, 3, 12,
				true, 50, 5000, null, 1, false, false, true, false, false, false, null, null);
		assertEquals(Action.REORGANIZE, IndexPlanner.decide(new IndexPolicy("p"), ENTERPRISE_2012, partition).action());
		assertEquals(Action.REBUILD, IndexPlanner.decide(new IndexPolicy("p"), ENTERPRISE_2022, partition).action());
		// 2008 R2: (max) data cannot be rebuilt online
		IndexEnvironment r2 = new IndexEnvironment("SQL Server", 10, true, false, false, false, false);
		IndexMeasurement max = new IndexMeasurement("dbo", "orders", 100, "pk", 1, IndexKind.CLUSTERED, 1, 1, true, 50,
				5000, null, 1, false, false, true, false, false, true, null, null);
		assertEquals(Action.REORGANIZE, IndexPlanner.decide(new IndexPolicy("p"), r2, max).action());
		assertTrue(IndexPlanner.decide(new IndexPolicy("p"), ENTERPRISE_2012, max).online());
	}

	@Test
	void requiredResumableIsUnsupportedWhenNotPossible() {
		IndexPolicy required = policy(new Rebuild(null, null, Resumable.REQUIRED, null, false, null));
		IndexPlanItem item = IndexPlanner.decide(required, ENTERPRISE_2012, index(50, 5000));
		assertEquals(Action.UNSUPPORTED, item.action());
		IndexMeasurement computed = new IndexMeasurement("dbo", "orders", 100, "ix", 2, IndexKind.NONCLUSTERED, 1, 1,
				true, 50, 5000, null, 1, false, false, true, false, false, false, "the index has a computed key column",
				null);
		IndexPlanItem preferred = IndexPlanner.decide(new IndexPolicy("p"), ENTERPRISE_2022, computed);
		assertEquals(Action.REBUILD, preferred.action());
		assertFalse(preferred.resumable());
		assertTrue(preferred.reasons().getFirst().contains("computed"));
	}

	@Test
	void invalidCombinationsFailThePolicy() {
		IndexPolicy policy = policy(new Rebuild(null, null, Resumable.REQUIRED, null, true, null));
		IndexPolicyResult result = IndexPlanner.plan(policy, ENTERPRISE_2022, List.of(), List.of(index(50, 5000)),
				List.of());
		assertEquals(IndexPolicyResult.Status.VALIDATION_FAILED, result.status());
		assertEquals(Action.INVALID, result.items().getFirst().action());
	}

	@Test
	void lowPriorityNeedsWholeMinutes() {
		assertThrows(IllegalArgumentException.class,
				() -> new IndexPolicy.LowPriority(Duration.ofSeconds(90), IndexPolicy.AbortAfterWait.SELF));
		assertEquals(IndexPolicy.AbortAfterWait.NONE,
				new IndexPolicy.LowPriority(Duration.ofMinutes(5), null).abortAfterWait());
	}

	@Test
	void selectResolvesNamesAndExcludesWithGlobs() {
		List<TableIdentity> tables = List.of(new TableIdentity(1, "dbo", "orders"),
				new TableIdentity(2, "dbo", "staging_orders"), new TableIdentity(3, "sales", "orders"),
				new TableIdentity(4, "dbo", "Customers"));
		Map<String, List<IndexPlanIssue>> issues = new LinkedHashMap<>();
		Map<String, List<TableIdentity>> selected = IndexPlanner.select(List.of(
				new IndexPolicy("all", List.of(), List.of("dbo.staging_*", "nothing_*"), 1000, 10, 30, null, null,
						null),
				new IndexPolicy("named", List.of("customers", "orders", "missing"), List.of(), 1000, 10, 30, null, null,
						null)),
				tables, issues);
		assertEquals(List.of(4L, 1L, 3L), selected.get("all").stream().map(TableIdentity::id).toList());
		assertEquals(List.of(IndexPlanIssue.Code.EXCLUDE_MATCHES_NOTHING),
				issues.get("all").stream().map(IndexPlanIssue::code).toList());
		// customers matches case-insensitively; orders is in two schemas
		assertEquals(List.of(4L), selected.get("named").stream().map(TableIdentity::id).toList());
		assertEquals(
				List.of(IndexPlanIssue.Code.AMBIGUOUS_TABLE, IndexPlanIssue.Code.TABLE_NOT_FOUND,
						IndexPlanIssue.Code.DUPLICATE_POLICY_TABLE),
				issues.get("named").stream().map(IndexPlanIssue::code).toList());
	}

	@Test
	void approvedPlanAllowsTheSameOrALighterOperation() {
		IndexMeasurement m = index(50, 5000);
		IndexApprovedPlan plan = new IndexApprovedPlan(new DatabaseIdentity("s", "d", "n"),
				Map.of("p", Map.of(m.key(), Action.REORGANIZE)));
		assertNull(plan.drift("p", m, Action.REORGANIZE));
		assertNull(plan.drift("p", m, Action.NONE));
		assertTrue(plan.drift("p", m, Action.REBUILD).startsWith("DRIFTED"));
		IndexMeasurement other = new IndexMeasurement("dbo", "orders", 100, "ix_new", 3, IndexKind.NONCLUSTERED, 1, 1,
				true, 50, 5000, null, 1, false, false, true, false, false, false, null, null);
		assertNull(plan.drift("p", other, Action.NONE));
		assertTrue(plan.drift("p", other, Action.REORGANIZE).startsWith("DRIFTED"));
		assertTrue(plan.drift("q", m, Action.NONE) != null);
	}

	@Test
	void pausedRebuildsAreReported() {
		IndexMeasurement paused = index(50, 5000)
				.withPaused(new IndexMeasurement.PausedRebuild(Instant.parse("2026-12-24T01:00:00Z"), 40));
		IndexPolicyResult result = IndexPlanner.plan(new IndexPolicy("p"), ENTERPRISE_2022, List.of(), List.of(paused),
				List.of());
		assertEquals(IndexPlanIssue.Code.PAUSED_REBUILD, result.issues().getFirst().code());
		assertEquals(IndexPolicyResult.Status.CHANGES, result.status());
	}
}
