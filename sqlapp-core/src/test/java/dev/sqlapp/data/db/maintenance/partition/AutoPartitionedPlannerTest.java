package dev.sqlapp.data.db.maintenance.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Code;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Severity;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class AutoPartitionedPlannerTest {

	private static final Instant NOW = Instant.parse("2026-04-15T00:00:00Z");

	/**
	 * Locks down the exact pre-change SHA-256 policyFingerprint for existing DETACH
	 * policies so adding PartitionExpiry.targetTable and explicit flags does not
	 * invalidate approved plans.
	 */
	@Test
	void policyFingerprintMatchesPreChangeHashForDetachPolicy() {
		PartitionExpiry expiry = new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 2,
				false, new PartitionExpiry.Archive("archive", 1), new PartitionExpiry.Drop(Period.ofMonths(3), 1));
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "public", "events", PartitionInterval.MONTH,
				ZoneId.of("Asia/Tokyo"), null, 12, null, expiry);

		String expectedInput = String.join("\n", "events-monthly", "public", "events", "MONTH", "Asia/Tokyo", "1",
				"P12M", "{table}_p{start:yyyyMM}",
				"PartitionExpiry[action=DETACH, mode=NORMAL, maxPerRun=2, finalizePending=false, "
						+ "archive=Archive[schemaName=archive, maxPerRun=1], drop=Drop[after=P3M, maxPerRun=1]]",
				"null");
		String expectedSha = PartitionPlanner.sha256(expectedInput);

		assertEquals(expectedSha, PartitionMaintenance.policyFingerprint(policy));
		assertEquals("cd944dfa7688310fbcac0be545e14d19918ed8152bbcc452186bc76e551a572c",
				PartitionMaintenance.policyFingerprint(policy));
	}

	@Test
	void rejectsInvalidOptionsOnAutoPartitionedTable() {
		PartitionPlanner planner = new PartitionPlanner();
		Table table = new Table("events");
		table.setSchemaName("analytics");
		PartitionKey.Resolver resolver = keyResolver(PartitionKey.converted("ts", "DateTime('UTC')",
				OffsetDateTime.class, "toYYYYMM(ts)", PartitionInterval.MONTH, ZoneId.of("UTC")));

		// Missing retention
		PartitionPolicy noRetention = new PartitionPolicy("p1", "analytics", "events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), null, null, null);
		PartitionPlan p1 = planner.plan(noRetention, table, List.of(), List.of(), autoDdlFactory(), null, NOW, null,
				resolver, true);
		assertTrue(p1.stopped());
		assertTrue(p1.issues().stream().anyMatch(i -> i.code() == Code.INVALID_POLICY_OPTION && i.isError()));

		// Explicit ahead and nameTemplate
		PartitionPolicy withAhead = new PartitionPolicy("p2", "analytics", "events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), 0, 12, "{table}_{start:yyyyMM}", PartitionExpiry.dropPartition(1));
		PartitionPlan p2 = planner.plan(withAhead, table, List.of(), List.of(), autoDdlFactory(), null, NOW, null,
				resolver, true);
		assertTrue(p2.stopped());
		assertEquals(2, p2.issues().stream().filter(i -> i.code() == Code.INVALID_POLICY_OPTION).count());
	}

	@Test
	void plansDropPartitionEmitsInJvmWarningAndSkipsCreates() {
		PartitionPlanner planner = new PartitionPlanner();
		Table table = new Table("events");
		table.setSchemaName("analytics");
		PartitionKey.Resolver resolver = keyResolver(PartitionKey.converted("ts", "DateTime('UTC')",
				OffsetDateTime.class, "toYYYYMM(ts)", PartitionInterval.MONTH, ZoneId.of("UTC")));
		PartitionPolicy policy = new PartitionPolicy("p1", "analytics", "events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), null, 12, null, PartitionExpiry.dropPartition(1));
		List<ExistingPartition> existing = List.of(monthPart("202502", 2025, 2), monthPart("202503", 2025, 3),
				monthPart("202604", 2026, 4));

		PartitionPlan plan = planner.plan(policy, table, existing, List.of(), autoDdlFactory(), null, NOW, null,
				resolver, true);

		assertFalse(plan.stopped());
		assertTrue(plan.creates().isEmpty());
		assertEquals(2, plan.expired().size());
		assertEquals(1, plan.expiries().size());
		assertEquals("202502", plan.expiries().getFirst().name());
		assertEquals(PartitionExpiry.Action.DROP_PARTITION, plan.expiries().getFirst().effectiveExpiryAction());
		assertTrue(plan.expiries().getFirst().isReady());
		assertEquals(1, plan.expiryDeferred());
		assertTrue(plan.issues().stream()
				.anyMatch(i -> i.code() == Code.IN_JVM_RUN_LOCK && i.severity() == Severity.WARNING));
	}

	@Test
	void stateFingerprintIgnoresNewActivePartitionsButDetectsNewExpiredPartitions() {
		PartitionPolicy policy = new PartitionPolicy("p1", "analytics", "events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), null, 12, null, PartitionExpiry.dropPartition(1));
		PartitionKey.Resolver resolver = keyResolver(PartitionKey.converted("ts", "DateTime('UTC')",
				OffsetDateTime.class, "toYYYYMM(ts)", PartitionInterval.MONTH, ZoneId.of("UTC")));

		PartitionMaintenanceResult r1 = runAutoMaintenance(policy, resolver,
				List.of(monthPart("202502", 2025, 2), monthPart("202604", 2026, 4)));
		// Adding a new active/future partition (202605) does not invalidate
		// stateFingerprint
		PartitionMaintenanceResult r2 = runAutoMaintenance(policy, resolver,
				List.of(monthPart("202502", 2025, 2), monthPart("202604", 2026, 4), monthPart("202605", 2026, 5)));
		// Adding a new expired partition (202503) invalidates stateFingerprint
		PartitionMaintenanceResult r3 = runAutoMaintenance(policy, resolver,
				List.of(monthPart("202502", 2025, 2), monthPart("202503", 2025, 3), monthPart("202604", 2026, 4)));

		String fp1 = r1.results().getFirst().stateFingerprint();
		String fp2 = r2.results().getFirst().stateFingerprint();
		String fp3 = r3.results().getFirst().stateFingerprint();
		assertEquals(fp1, fp2);
		assertNotEquals(fp1, fp3);
	}

	@Test
	void hourPolicyOnOffsetDateTimeRejectsDstTimeZone() {
		PartitionPlanner planner = new PartitionPlanner();
		Table table = new Table("events");
		table.setSchemaName("analytics");
		PartitionKey.Resolver resolver = keyResolver(PartitionKey.converted("ts", "DateTime('America/New_York')",
				OffsetDateTime.class, "toStartOfHour(ts)", PartitionInterval.HOUR, ZoneId.of("America/New_York")));
		PartitionPolicy policy = new PartitionPolicy("p1", "analytics", "events", PartitionInterval.HOUR,
				ZoneId.of("America/New_York"), null, 24, null, PartitionExpiry.dropPartition(1));

		PartitionPlan plan = planner.plan(policy, table, List.of(), List.of(), autoDdlFactory(), null, NOW, null,
				resolver, true);

		assertTrue(plan.stopped());
		assertTrue(plan.issues().stream().anyMatch(i -> i.code() == Code.TIME_ZONE_NOT_FIXED && i.isError()));
	}

	private static PartitionMaintenanceResult runAutoMaintenance(PartitionPolicy policy, PartitionKey.Resolver resolver,
			List<ExistingPartition> partitions) {
		Catalog catalog = new Catalog();
		Schema schema = new Schema("analytics");
		Table table = new Table("events");
		table.setSchemaName("analytics");
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		Dialect dialect = new Dialect(() -> null) {
			private static final long serialVersionUID = 1L;

			@Override
			public PartitionInspector createPartitionInspector() {
				return new PartitionInspector() {
					@Override
					public boolean isAutoPartitioned(Table parent) {
						return true;
					}

					@Override
					public List<ExistingPartition> partitionsOf(Table parent, java.util.Collection<Table> tables) {
						return partitions;
					}
				};
			}

			@Override
			public PartitionDdlFactory createPartitionDdlFactory() {
				return autoDdlFactory();
			}
		};
		return PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(dialect, PartitionEnvironment.UNKNOWN, NOW, null, resolver));
	}

	private static ExistingPartition monthPart(String id, int year, int month) {
		OffsetDateTime lower = LocalDate.of(year, month, 1).atStartOfDay().atOffset(ZoneOffset.UTC);
		OffsetDateTime upper = lower.plusMonths(1);
		PartitionBound bound = PartitionBound.range(List.of(PartitionBoundValue.of(lower.toString(), lower)),
				List.of(PartitionBoundValue.of(upper.toString(), upper)), id);
		return new ExistingPartition("analytics", id, bound);
	}

	private static PartitionKey.Resolver keyResolver(PartitionKey key) {
		return new PartitionKey.Resolver() {
			@Override
			public PartitionKey resolve(Table parent) {
				return key;
			}

			@Override
			public List<Instant> truncate(PartitionKey k, List<Instant> values) {
				return values;
			}
		};
	}

	private static PartitionDdlFactory autoDdlFactory() {
		return new PartitionDdlFactory() {
			@Override
			public Set<PartitionOperation> supportedOperations() {
				return EnumSet.of(PartitionOperation.DROP_PARTITION);
			}

			@Override
			public boolean usesInJvmRunLock() {
				return true;
			}

			@Override
			public boolean requiresNoTransaction(DetachMode mode) {
				return true;
			}

			@Override
			public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
				throw new UnsupportedOperationException();
			}

			@Override
			public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
				throw new UnsupportedOperationException();
			}

			@Override
			public List<SqlOperation> dropPartition(Table parent, Table partition) {
				return List.of(new SqlOperation("DROP PARTITION ID '" + partition.getName() + "'",
						SqlType.DROP_PARTITION, partition));
			}
		};
	}
}
