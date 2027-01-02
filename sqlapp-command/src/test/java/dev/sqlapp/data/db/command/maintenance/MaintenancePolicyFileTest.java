package dev.sqlapp.data.db.command.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;

class MaintenancePolicyFileTest {

	@Test
	void readsThePartitionsSection() {
		MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read("""
				partitions:
				  - id: events-monthly
				    table: public.events
				    interval: MONTH
				    timeZone: Asia/Tokyo
				  - id: logs-daily
				    table: logs
				    interval: DAY
				    timeZone: UTC
				""");
		assertEquals(Set.of(MaintenanceKind.PARTITIONS), policies.kinds());
		assertEquals(2, policies.partitions().size());
		assertEquals("events-monthly", policies.partitions().get(0).id());
		assertEquals("logs-daily", policies.partitions().get(1).id());
	}

	@Test
	void readsTheRowPurgeSectionBesideThePartitions() {
		MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read("""
				partitions:
				  - id: events-monthly
				    table: public.events
				    interval: MONTH
				    timeZone: Asia/Tokyo
				rowPurge:
				  - id: jobs-90d
				    table: public.job_history
				    column: created_at
				    timeZone: Asia/Tokyo
				    retention: { days: 90 }
				    action: DELETE
				""");
		assertEquals(Set.of(MaintenanceKind.PARTITIONS, MaintenanceKind.ROW_PURGE), policies.kinds());
		assertEquals(1, policies.partitions().size());
		assertEquals("jobs-90d", policies.rowPurge().getFirst().id());
	}

	@Test
	void readsTheIndexesSection() {
		MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read("""
				indexes:
				  - id: sales
				    tables: [dbo.orders, order_lines]
				    excludeTables: [dbo.staging_*]
				    minPageCount: 500
				    reorganizeFrom: 5.5
				    rebuildFrom: 40
				    scanMode: sampled
				    rebuild:
				      online: PREFERRED
				      offlineFallback: SKIP
				      resumable: OFF
				      maxDop: 4
				      sortInTempdb: true
				      waitAtLowPriority: { maxDuration: PT5M, abortAfterWait: SELF }
				    statementTimeout: PT30M
				  - id: everything
				""");
		assertEquals(Set.of(MaintenanceKind.INDEXES), policies.kinds());
		IndexPolicy sales = policies.indexes().getFirst();
		assertEquals(List.of("dbo.orders", "order_lines"), sales.tables());
		assertEquals(List.of("dbo.staging_*"), sales.excludeTables());
		assertEquals(500, sales.minPageCount());
		assertEquals(5.5, sales.reorganizeFrom());
		assertEquals(40, sales.rebuildFrom());
		assertEquals(IndexPolicy.ScanMode.SAMPLED, sales.scanMode());
		assertEquals(IndexPolicy.Online.PREFERRED, sales.rebuild().online());
		assertEquals(IndexPolicy.OfflineFallback.SKIP, sales.rebuild().offlineFallback());
		assertEquals(IndexPolicy.Resumable.OFF, sales.rebuild().resumable());
		assertEquals(4, sales.rebuild().maxDop());
		assertTrue(sales.rebuild().sortInTempdb());
		assertEquals(Duration.ofMinutes(5), sales.rebuild().waitAtLowPriority().maxDuration());
		assertEquals(IndexPolicy.AbortAfterWait.SELF, sales.rebuild().waitAtLowPriority().abortAfterWait());
		assertEquals(Duration.ofMinutes(30), sales.statementTimeout());
		IndexPolicy everything = policies.indexes().get(1);
		assertEquals(List.of(), everything.tables());
		assertEquals(IndexPolicy.DEFAULT_MIN_PAGE_COUNT, everything.minPageCount());
		assertEquals(IndexPolicy.Rebuild.DEFAULT, everything.rebuild());
	}

	@Test
	void reportsIndexErrorsWithTheirPlace() {
		CommandException e = assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("""
				indexes:
				  - id: a
				    rebuildFrom: 120
				  - id: b
				    reorganizeFrom: 50
				    rebuildFrom: 30
				  - id: c
				    rebuild: { online: SOMETIMES }
				  - id: d
				    rebuild: { waitAtLowPriority: { maxDuration: PT90S } }
				  - id: e
				    fillFactor: 80
				  - id: f
				    tables: [a.b.c]
				"""));
		String message = e.getMessage();
		assertTrue(message.contains("indexes[0].rebuildFrom"), message);
		assertTrue(message.contains("indexes[1].reorganizeFrom"), message);
		assertTrue(message.contains("indexes[2].rebuild.online"), message);
		assertTrue(message.contains("indexes[3].rebuild.waitAtLowPriority.maxDuration"), message);
		assertTrue(message.contains("indexes[4].fillFactor: unknown key"), message);
		assertTrue(message.contains("indexes[5].tables[0]"), message);
	}

	@Test
	void policyIdsAreUniqueAcrossSections() {
		CommandException e = assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("""
				rowPurge:
				  - id: shared
				    table: public.job_history
				    column: created_at
				    timeZone: UTC
				    retention: { days: 90 }
				indexes:
				  - id: shared
				"""));
		assertTrue(e.getMessage().contains("indexes: policy id shared is used in rowPurge too"), e.getMessage());
	}

	@Test
	void reportsErrorsWithTheirPlaceInTheSection() {
		CommandException e = assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("""
				partitions:
				  - id: bad
				    table: events
				    interval: WEEK
				    timeZone: UTC
				"""));
		assertTrue(e.getMessage().contains("partitions[0].interval"), e.getMessage());
	}

	@Test
	void requiresASection() {
		for (String yaml : new String[] { "", "{}", "partitions: []", "partitions: [ {" }) {
			assertThrows(CommandException.class, () -> MaintenancePolicyFile.read(yaml), yaml);
		}
	}

	/** The root of the file of the separate partition tasks is no longer read. */
	@Test
	void rejectsAnUnknownSection() {
		CommandException e = assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("""
				policies:
				  - id: events
				    table: events
				    interval: MONTH
				    timeZone: UTC
				"""));
		assertTrue(e.getMessage().contains("policies: unknown section"), e.getMessage());
		assertTrue(e.getMessage().contains("partitions, rowPurge, indexes, statistics, housekeeping"),
				e.getMessage());
	}

	@Test
	void readsTheHousekeepingSection() {
		MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read("""
				housekeeping:
				  runRecords:
				    keep: { days: 90 }
				    keepLatest: 5
				""");
		assertEquals(Set.of(MaintenanceKind.HOUSEKEEPING), policies.kinds());
		assertEquals(90, policies.housekeeping().runRecords().keep().count());
		assertEquals(dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPolicy.Keep.Unit.DAYS,
				policies.housekeeping().runRecords().keep().unit());
		assertEquals(5, policies.housekeeping().runRecords().keepLatest());
	}

	@Test
	void reportsHousekeepingErrorsWithTheirPlace() {
		CommandException e = assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("""
				housekeeping:
				  runRecords:
				    keep: { days: 0 }
				    keepLatest: -1
				    extra: true
				"""));
		String message = e.getMessage();
		assertTrue(message.contains("housekeeping.runRecords.keep.days"), message);
		assertTrue(message.contains("housekeeping.runRecords.keepLatest"), message);
		assertTrue(message.contains("housekeeping.runRecords.extra: unknown key"), message);
	}

	@Test
	void readsTheStatisticsSection() {
		MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read("""
				statistics:
				  - id: defaults
				  - id: sales
				    tables: [dbo.orders]
				    excludeTables: [dbo.staging_*]
				    minModifications: 500
				    modificationRatio: 0.05
				    maxAge: P7D
				    sample: 20
				    statementTimeout: PT10M
				  - id: full
				    enabled: false
				    sample: fullscan
				""");
		assertEquals(java.util.Set.of(MaintenanceKind.STATISTICS), policies.kinds());
		assertEquals(List.of(new StatisticsPolicy("defaults"),
				new StatisticsPolicy("sales", List.of("dbo.orders"), List.of("dbo.staging_*"), 500, 0.05,
						Duration.ofDays(7), StatisticsPolicy.Sample.percent(20), Duration.ofMinutes(10))),
				policies.statistics());
		assertEquals(List.of("full"), policies.disabledPolicies(MaintenanceKind.STATISTICS));
	}

	@Test
	void everyErrorOfTheStatisticsSectionNamesItsPlace() {
		CommandException e = assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("""
				indexes:
				  - id: same
				statistics:
				  - id: same
				  - { id: a, minModifications: 0 }
				  - { id: b, modificationRatio: 10 }
				  - { id: c, maxAge: 7 days }
				  - { id: d, sample: 0 }
				  - { id: e, sample: HALF }
				  - { id: f, samples: 20 }
				"""));
		String message = e.getMessage();
		for (String expected : List.of("statistics: policy id same is used in indexes too",
				"statistics[1].minModifications", "statistics[2].modificationRatio", "statistics[3].maxAge",
				"statistics[4].sample", "statistics[5].sample", "statistics[6].samples: unknown key")) {
			assertTrue(message.contains(expected), expected + " in " + message);
		}
	}

	@Test
	void supportsEnabledFlagPerPolicyAndSection() {
		MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read("""
				partitions:
				  - id: events-active
				    table: public.events
				    interval: MONTH
				    timeZone: Asia/Tokyo
				  - id: events-paused
				    enabled: false
				    table: public.old_events
				    interval: MONTH
				    timeZone: Asia/Tokyo
				rowPurge:
				  - id: jobs-paused
				    enabled: false
				    table: public.job_history
				    column: created_at
				    timeZone: UTC
				    retention: { days: 90 }
				indexes:
				  - id: idx-active
				    enabled: true
				  - id: idx-paused
				    enabled: false
				housekeeping:
				  enabled: false
				  runRecords:
				    keep: { days: 30 }
				""");
		assertTrue(policies.enabled());
		assertEquals(Set.of(MaintenanceKind.PARTITIONS, MaintenanceKind.ROW_PURGE, MaintenanceKind.INDEXES,
				MaintenanceKind.HOUSEKEEPING), policies.kinds());
		assertEquals(List.of("events-active"), policies.partitions().stream().map(p -> p.id()).toList());
		assertEquals(List.of(), policies.rowPurge());
		assertEquals(List.of("idx-active"), policies.indexes().stream().map(IndexPolicy::id).toList());
		org.junit.jupiter.api.Assertions.assertNull(policies.housekeeping());
		assertEquals(List.of("events-paused"), policies.disabledPolicies(MaintenanceKind.PARTITIONS));
		assertEquals(List.of("jobs-paused"), policies.disabledPolicies(MaintenanceKind.ROW_PURGE));
		assertEquals(List.of("idx-paused"), policies.disabledPolicies(MaintenanceKind.INDEXES));
		assertEquals(List.of("housekeeping"), policies.disabledPolicies(MaintenanceKind.HOUSEKEEPING));
		assertTrue(policies.hasDisabledPolicies());
	}

	@Test
	void supportsRootEnabledFalseAndStillValidatesAllSections() {
		MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read("""
				enabled: false
				partitions:
				  - id: events
				    table: public.events
				    interval: MONTH
				    timeZone: UTC
				rowPurge:
				  - id: jobs
				    table: public.job_history
				    column: created_at
				    timeZone: UTC
				    retention: { days: 30 }
				indexes:
				  - id: idx
				housekeeping:
				  runRecords:
				    keep: { days: 30 }
				""");
		org.junit.jupiter.api.Assertions.assertFalse(policies.enabled());
		assertEquals(List.of(), policies.partitions());
		assertEquals(List.of(), policies.rowPurge());
		assertEquals(List.of(), policies.indexes());
		org.junit.jupiter.api.Assertions.assertNull(policies.housekeeping());
		assertEquals(List.of("events"), policies.disabledPolicies(MaintenanceKind.PARTITIONS));
		assertEquals(List.of("jobs"), policies.disabledPolicies(MaintenanceKind.ROW_PURGE));
		assertEquals(List.of("idx"), policies.disabledPolicies(MaintenanceKind.INDEXES));
		assertEquals(List.of("housekeeping"), policies.disabledPolicies(MaintenanceKind.HOUSEKEEPING));

		CommandException invalid = assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("""
				enabled: false
				partitions:
				  - id: bad
				    table: public.events
				    interval: WEEK
				    timeZone: UTC
				"""));
		assertTrue(invalid.getMessage().contains("partitions[0].interval"), invalid.getMessage());
	}

	@Test
	void rejectsNonBooleanEnabledValues() {
		CommandException e = assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("""
				enabled: "false"
				partitions:
				  - id: p1
				    enabled: "no"
				    table: public.events
				    interval: MONTH
				    timeZone: UTC
				rowPurge:
				  - id: r1
				    enabled: 0
				    table: public.jobs
				    column: created_at
				    timeZone: UTC
				    retention: { days: 30 }
				indexes:
				  - id: i1
				    enabled: "true"
				housekeeping:
				  enabled: 1
				  runRecords:
				    keep: { days: 30 }
				"""));
		String message = e.getMessage();
		assertTrue(message.contains("enabled: a boolean is required"), message);
		assertTrue(message.contains("partitions[0].enabled"), message);
		assertTrue(message.contains("rowPurge[0].enabled"), message);
		assertTrue(message.contains("indexes[0].enabled"), message);
		assertTrue(message.contains("housekeeping.enabled"), message);
	}

	@Test
	void stillRejectsDuplicateIdsWhenDisabled() {
		CommandException e = assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("""
				partitions:
				  - id: shared
				    enabled: false
				    table: public.events
				    interval: MONTH
				    timeZone: UTC
				indexes:
				  - id: shared
				"""));
		assertTrue(e.getMessage().contains("indexes: policy id shared is used in partitions too"), e.getMessage());
	}
}
