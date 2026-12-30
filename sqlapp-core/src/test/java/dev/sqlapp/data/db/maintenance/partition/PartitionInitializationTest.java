/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.maintenance.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Code;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/**
 * Unit tests for Phase 2 empty-table partition initialization, {@code start},
 * {@code subpartitionBy}, fingerprints, and approval operations.
 */
class PartitionInitializationTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final Instant NOW = Instant.parse("2026-06-15T00:00:00Z");

	private static PartitionPolicy policy(String partitionBy, LocalDateTime start, SubpartitionPolicy sub,
			Integer retention, Integer maxPartitions, PartitionExpiry expiry) {
		return new PartitionPolicy("events-monthly", "app", "events", PartitionInterval.MONTH, TOKYO, 2, retention,
				null, expiry, null, maxPartitions, null, partitionBy, start, sub);
	}

	private static Catalog catalogWithPlainTable() {
		Catalog catalog = new Catalog("app");
		Schema schema = new Schema("app");
		Table table = new Table("events");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("created_at").setDataType(DataType.DATETIME).setNotNull(true));
		table.getColumns().add(new Column("tenant_id").setDataType(DataType.INT).setNotNull(true));
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		return catalog;
	}

	private static Dialect stubDialect(boolean supportsInit, boolean supportsHashSub, Integer hardLimit) {
		return new Dialect(() -> null) {
			@Override
			public PartitionInspector createPartitionInspector() {
				return new PartitionInspector() {
					@Override
					public List<ExistingPartition> partitionsOf(Table parent, java.util.Collection<Table> tables) {
						return List.of();
					}

					@Override
					public List<PartitionPlanIssue> validateInitialization(Table table, PartitionPolicy policy,
							java.util.Collection<Table> tables) {
						return List.of();
					}
				};
			}

			@Override
			public PartitionDdlFactory createPartitionDdlFactory() {
				return new PartitionDdlFactory() {
					@Override
					public Integer maxTotalPartitions() {
						return hardLimit;
					}

					@Override
					public Set<PartitionOperation> supportedOperations() {
						EnumSet<PartitionOperation> ops = EnumSet.of(PartitionOperation.CREATE_RANGE);
						if (supportsInit) {
							ops.add(PartitionOperation.INITIALIZE);
						}
						if (supportsHashSub) {
							ops.add(PartitionOperation.INITIALIZE_HASH_SUBPARTITION);
						}
						return ops;
					}

					@Override
					public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
						return List.of(new SqlOperation("ALTER TABLE ADD " + partition.getName(), SqlType.ALTER));
					}

					@Override
					public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
						return List.of();
					}

					@Override
					public List<SqlOperation> initializeTable(Table table, PartitionPolicy policy, PartitionKey key,
							List<PlannedPartition> initialPartitions) {
						return List.of(new SqlOperation("ALTER TABLE " + table.getName() + " PARTITION BY RANGE ("
								+ key.columnName() + ")", SqlType.ALTER));
					}
				};
			}
		};
	}

	@Test
	void validatesPolicyArguments() {
		assertThrows(IllegalArgumentException.class,
				() -> policy(null, LocalDateTime.of(2026, 1, 1, 0, 0), null, null, null, null));
		assertThrows(IllegalArgumentException.class,
				() -> policy(null, null, new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4), null,
						null, null));
		assertThrows(IllegalArgumentException.class,
				() -> policy("created_at", null, new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "created_at", 4),
						null, null, null));
		assertThrows(IllegalArgumentException.class,
				() -> new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 1));
	}

	@Test
	void policyFingerprintIncludesPartitionByStartAndSubpartitionBy() {
		PartitionPolicy base = policy(null, null, null, null, null, null);
		PartitionPolicy withKey = policy("created_at", null, null, null, null, null);
		PartitionPolicy withStart = policy("created_at", LocalDateTime.of(2026, 4, 1, 0, 0), null, null, null, null);
		PartitionPolicy withSub4 = policy("created_at", LocalDateTime.of(2026, 4, 1, 0, 0),
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4), null, null, null);
		PartitionPolicy withSub8 = policy("created_at", LocalDateTime.of(2026, 4, 1, 0, 0),
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 8), null, null, null);
		PartitionPolicy withSubOtherCol = policy("created_at", LocalDateTime.of(2026, 4, 1, 0, 0),
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "org_id", 4), null, null, null);

		assertNotEquals(PartitionMaintenance.policyFingerprint(base), PartitionMaintenance.policyFingerprint(withKey));
		assertNotEquals(PartitionMaintenance.policyFingerprint(withKey),
				PartitionMaintenance.policyFingerprint(withStart));
		assertNotEquals(PartitionMaintenance.policyFingerprint(withStart),
				PartitionMaintenance.policyFingerprint(withSub4));
		assertNotEquals(PartitionMaintenance.policyFingerprint(withSub4),
				PartitionMaintenance.policyFingerprint(withSub8));
		assertNotEquals(PartitionMaintenance.policyFingerprint(withSub4),
				PartitionMaintenance.policyFingerprint(withSubOtherCol));
	}

	@Test
	void plansEmptyTableInitializationWithStartAndSubpartitionBy() {
		PartitionPolicy pol = policy("created_at", LocalDateTime.of(2026, 4, 15, 10, 0),
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4), 6, 20, null);
		PartitionPlanOptions options = new PartitionPlanOptions(stubDialect(true, true, 8192),
				new PartitionEnvironment("TestDB", "1.0", IdentifierLimit.characters(64)), NOW, null, null,
				t -> PartitionApplySupport.EmptyTableCheck.ofEmpty());

		PartitionMaintenanceResult res = PartitionMaintenance.plan(catalogWithPlainTable(), List.of(pol), options);
		PartitionPolicyResult pr = res.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
		assertNotNull(pr.plan().initialization());
		// start floored to 2026-04-01 through 2026-06 + ahead(2) = 2026-08 => 5 periods
		assertEquals(5, pr.plan().initialization().initialPartitions().size());
		assertEquals("events_p202604", pr.plan().initialization().initialPartitions().getFirst().name());
		assertEquals("events_p202608", pr.plan().initialization().initialPartitions().getLast().name());
		assertEquals(1, PartitionApprovedPlan.operations(pr.plan()).size());
		assertEquals(PartitionApprovedPlan.Operation.INITIALIZE_TABLE,
				PartitionApprovedPlan.operations(pr.plan()).getFirst().operation());
	}

	@Test
	void rejectsNonEmptyTableWithApproximateRowCount() {
		PartitionPolicy pol = policy("created_at", null, null, null, null, null);
		PartitionPlanOptions options = new PartitionPlanOptions(stubDialect(true, true, 8192),
				new PartitionEnvironment("TestDB", "1.0", IdentifierLimit.characters(64)), NOW, null, null,
				t -> PartitionApplySupport.EmptyTableCheck.notEmpty(42L));

		PartitionPolicyResult pr = PartitionMaintenance.plan(catalogWithPlainTable(), List.of(pol), options).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, pr.status());
		assertNull(pr.plan().initialization());
		assertTrue(pr.issues().stream().anyMatch(i -> i.code() == Code.TABLE_NOT_EMPTY && i.message().contains("42")),
				() -> pr.issues().toString());
	}

	@Test
	void validatesStartAgainstCurrentRetentionAndMaxPartitions() {
		PartitionPlanOptions options = new PartitionPlanOptions(stubDialect(true, true, 8192),
				new PartitionEnvironment("TestDB", "1.0", IdentifierLimit.characters(64)), NOW, null, null,
				t -> PartitionApplySupport.EmptyTableCheck.ofEmpty());

		// start after current (2026-07 > 2026-06)
		PartitionPolicy afterCurrent = policy("created_at", LocalDateTime.of(2026, 7, 1, 0, 0), null, null, null, null);
		PartitionPolicyResult r1 = PartitionMaintenance.plan(catalogWithPlainTable(), List.of(afterCurrent), options)
				.results().getFirst();
		assertTrue(r1.issues().stream().anyMatch(i -> i.code() == Code.INVALID_POLICY_OPTION),
				() -> r1.issues().toString());

		// start older than retention cutoff (2026-06 - 2 = 2026-04; start = 2026-03)
		PartitionPolicy beforeRetention = policy("created_at", LocalDateTime.of(2026, 3, 1, 0, 0), null, 2, null, null);
		PartitionPolicyResult r2 = PartitionMaintenance.plan(catalogWithPlainTable(), List.of(beforeRetention), options)
				.results().getFirst();
		assertTrue(r2.issues().stream().anyMatch(i -> i.code() == Code.INVALID_POLICY_OPTION),
				() -> r2.issues().toString());

		// initial periods (2026-01 .. 2026-08 = 8) exceeds maxPartitions(6)
		PartitionPolicy overMax = policy("created_at", LocalDateTime.of(2026, 1, 1, 0, 0), null, null, 6, null);
		PartitionPolicyResult r3 = PartitionMaintenance.plan(catalogWithPlainTable(), List.of(overMax), options)
				.results().getFirst();
		assertTrue(r3.issues().stream().anyMatch(i -> i.code() == Code.MANY_PARTITIONS), () -> r3.issues().toString());
	}

	@Test
	void rejectsSubpartitionByOnUnsupportedDialectAndWithExpiry() {
		PartitionPolicy withSub = policy("created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4), null, null, null);
		PartitionPlanOptions unsupportedOpts = new PartitionPlanOptions(stubDialect(true, false, null),
				new PartitionEnvironment("TestDB", "1.0", IdentifierLimit.characters(64)), NOW, null, null,
				t -> PartitionApplySupport.EmptyTableCheck.ofEmpty());
		PartitionPolicyResult r1 = PartitionMaintenance.plan(catalogWithPlainTable(), List.of(withSub), unsupportedOpts)
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, r1.status());
		assertTrue(r1.issues().stream().anyMatch(i -> i.code() == Code.UNSUPPORTED_OPERATION));

		// subpartitionBy + expiry reports UNSUPPORTED_OPERATION in expiryIssues
		PartitionPolicy withExpiry = policy("created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4), 3, null,
				new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1));
		PartitionPlanOptions supportedOpts = new PartitionPlanOptions(stubDialect(true, true, 8192),
				new PartitionEnvironment("TestDB", "1.0", IdentifierLimit.characters(64)), NOW, null, null,
				t -> PartitionApplySupport.EmptyTableCheck.ofEmpty());
		PartitionPolicyResult r2 = PartitionMaintenance.plan(catalogWithPlainTable(), List.of(withExpiry),
				supportedOpts).results().getFirst();
		assertTrue(r2.issues().stream().anyMatch(i -> i.code() == Code.UNSUPPORTED_OPERATION
				&& i.message().contains("remove expiry")), () -> r2.issues().toString());
	}

	@Test
	void checksKeyMismatchOnAlreadyPartitionedTable() {
		Catalog catalog = catalogWithPlainTable();
		Table events = catalog.getSchemas().get("app").getTables().get("events");
		Partitioning p = new Partitioning();
		p.setPartitioningType(PartitioningType.RangeColumns);
		p.getPartitioningColumns().add("created_at");
		events.setPartitioning(p);

		PartitionPolicy mismatch = policy("other_date", null, null, null, null, null);
		PartitionPlanOptions opts = new PartitionPlanOptions(stubDialect(true, true, 8192),
				new PartitionEnvironment("TestDB", "1.0", IdentifierLimit.characters(64)), NOW);
		PartitionPolicyResult res = PartitionMaintenance.plan(catalog, List.of(mismatch), opts).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, res.status());
		assertTrue(res.issues().stream().anyMatch(i -> i.code() == Code.KEY_MISMATCH), () -> res.issues().toString());
	}
}
