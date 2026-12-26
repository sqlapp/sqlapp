/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.clickhouse.DialectHolder;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenanceResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Code;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class ClickHousePartitionMaintenanceTest {

	private static final Dialect DIALECT = DialectHolder.defaultDialect;
	private static final Instant NOW = Instant.parse("2026-04-15T00:00:00Z");

	@Test
	void timeZonePrecedenceFunctionOverColumnOverServer() {
		Table t1 = table("events", "MergeTree", "toYYYYMM(ts, 'Asia/Tokyo')", "ts", "DateTime('UTC')");
		var r1 = ClickHousePartitionKeys.recognize(t1, "America/New_York");
		assertEquals(ZoneId.of("Asia/Tokyo"), r1.key().timeZone());
		assertEquals(OffsetDateTime.class, r1.key().valueClass());

		Table t2 = table("events", "MergeTree", "toYYYYMM(ts)", "ts", "DateTime('UTC')");
		var r2 = ClickHousePartitionKeys.recognize(t2, "Asia/Tokyo");
		assertEquals(ZoneId.of("UTC"), r2.key().timeZone());

		Table t3 = table("events", "MergeTree", "toYYYYMM(ts)", "ts", "DateTime");
		var r3 = ClickHousePartitionKeys.recognize(t3, "Asia/Tokyo");
		assertEquals(ZoneId.of("Asia/Tokyo"), r3.key().timeZone());

		Table t4 = table("events", "MergeTree", "toYYYYMM(ts)", "ts", "DateTime64(3)");
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> ClickHousePartitionKeys.recognize(t4, null));
	}

	@Test
	void rejectsDate32AndNullableColumns() {
		Table date32 = table("events", "MergeTree", "toYYYYMM(d)", "d", "Date32");
		assertThrows(PartitionKey.UnsupportedKeyException.class,
				() -> ClickHousePartitionKeys.recognize(date32, "UTC"));

		Table nullableDt = table("events", "MergeTree", "toYYYYMM(ts)", "ts", "Nullable(DateTime('UTC'))");
		assertThrows(PartitionKey.UnsupportedKeyException.class,
				() -> ClickHousePartitionKeys.recognize(nullableDt, "UTC"));

		Table nullableDate = table("events", "MergeTree", "toYYYYMM(d)", "d", "Nullable(Date)");
		assertThrows(PartitionKey.UnsupportedKeyException.class,
				() -> ClickHousePartitionKeys.recognize(nullableDate, "UTC"));
	}

	@Test
	void rejectsReplicatedAndNonMergeTreeEngines() {
		ClickHousePartitionInspector inspector = new ClickHousePartitionInspector();
		assertTrue(inspector.validateTable(table("t", "MergeTree", "toYYYYMM(ts)", "ts", "DateTime('UTC')"), List.of())
				.isEmpty());
		assertTrue(inspector
				.validateTable(table("t", "ReplacingMergeTree", "toYYYYMM(ts)", "ts", "DateTime('UTC')"), List.of())
				.isEmpty());

		assertFalse(inspector
				.validateTable(table("t", "ReplicatedMergeTree", "toYYYYMM(ts)", "ts", "DateTime('UTC')"), List.of())
				.isEmpty());
		assertFalse(inspector
				.validateTable(table("t", "SharedMergeTree", "toYYYYMM(ts)", "ts", "DateTime('UTC')"), List.of())
				.isEmpty());
		assertFalse(inspector.validateTable(table("t", "Memory", "toYYYYMM(ts)", "ts", "DateTime('UTC')"), List.of())
				.isEmpty());
	}

	@Test
	void parsesBoundsForSupportedExpressionsIncludingToStartOfHourEpoch() {
		var hourKey = ClickHousePartitionKeys
				.recognize(table("t", "MergeTree", "toStartOfHour(ts)", "ts", "DateTime('UTC')"), "UTC");
		// 2025-01-15T10:00:00Z = 1736935200
		PartitionBound hb = hourKey.parseBound("1736935200", "2025-01-15 10:00:00");
		assertEquals(OffsetDateTime.of(2025, 1, 15, 10, 0, 0, 0, ZoneOffset.UTC), hb.lower().getFirst().value());
		assertEquals(OffsetDateTime.of(2025, 1, 15, 11, 0, 0, 0, ZoneOffset.UTC), hb.upper().getFirst().value());

		var dateKey = ClickHousePartitionKeys.recognize(table("t", "MergeTree", "d", "d", "Date"), "UTC");
		PartitionBound db = dateKey.parseBound("20250115", "2025-01-15");
		assertEquals(LocalDate.of(2025, 1, 15), db.lower().getFirst().value());
		assertEquals(LocalDate.of(2025, 1, 16), db.upper().getFirst().value());

		// toStartOfDay on DateTime parses partition_id (Unix epoch seconds)
		var startOfDayKey = ClickHousePartitionKeys
				.recognize(table("t", "MergeTree", "toStartOfDay(ts)", "ts", "DateTime('UTC')"), "UTC");
		// 2025-01-31T00:00:00Z = 1738281600
		PartitionBound sod = startOfDayKey.parseBound("1738281600", "2025-01-31 00:00:00");
		assertEquals(OffsetDateTime.of(2025, 1, 31, 0, 0, 0, 0, ZoneOffset.UTC), sod.lower().getFirst().value());
		assertEquals(OffsetDateTime.of(2025, 2, 1, 0, 0, 0, 0, ZoneOffset.UTC), sod.upper().getFirst().value());

		// toStartOfDay on Date column is rejected
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> ClickHousePartitionKeys
				.recognize(table("t", "MergeTree", "toStartOfDay(d)", "d", "Date"), "UTC"));
	}

	@Test
	void rejectsAllZeroUuidTableAndChecksGrantMatching() {
		ClickHousePartitionInspector inspector = new ClickHousePartitionInspector();
		Table ordinary = table("t", "MergeTree", "toYYYYMM(ts)", "ts", "DateTime('UTC')");
		ordinary.getSpecifics().put(ClickHousePartitionInspector.TABLE_UUID_KEY,
				ClickHousePartitionInspector.ZERO_UUID);
		assertFalse(inspector.validateTable(ordinary, List.of()).isEmpty());

		assertTrue(ClickHousePartitionApplySupport
				.grantAllowsDropPartition("GRANT ALTER DELETE ON analytics.events TO role_a", "analytics", "events"));
		assertTrue(ClickHousePartitionApplySupport.grantAllowsDropPartition(
				"GRANT SELECT, ALTER DELETE ON `analytics`.`events` TO u", "analytics", "events"));
		assertTrue(ClickHousePartitionApplySupport
				.grantAllowsDropPartition("GRANT ALL ON *.* TO default WITH GRANT OPTION", "analytics", "events"));
		assertFalse(ClickHousePartitionApplySupport.grantAllowsDropPartition(
				"GRANT ALTER ADD COLUMN ON analytics.other_table TO u", "analytics", "events"));
		assertFalse(ClickHousePartitionApplySupport
				.grantAllowsDropPartition("GRANT ALTER ADD COLUMN ON analytics.events TO u", "analytics", "events"));
		assertFalse(ClickHousePartitionApplySupport
				.grantAllowsDropPartition("GRANT ALTER DELETE ON analytics.other_table TO u", "analytics", "events"));
		assertFalse(ClickHousePartitionApplySupport
				.grantAllowsDropPartition("GRANT ALTER DELETE(id) ON analytics.events TO u", "analytics", "events"));

		// MOVE source SELECT (rejects column-level) and target INSERT
		assertTrue(ClickHousePartitionApplySupport.grantAllowsMoveSourceSelect("GRANT SELECT ON analytics.events TO u",
				"analytics", "events"));
		assertFalse(ClickHousePartitionApplySupport
				.grantAllowsMoveSourceSelect("GRANT SELECT(id) ON analytics.events TO u", "analytics", "events"));
		assertTrue(ClickHousePartitionApplySupport.grantAllowsMoveTargetInsert(
				"GRANT INSERT ON analytics.events_archive TO u", "analytics", "events_archive"));
		assertFalse(ClickHousePartitionApplySupport.grantAllowsMoveTargetInsert(
				"GRANT SELECT ON analytics.events_archive TO u", "analytics", "events_archive"));
	}

	@Test
	void partialRevokeTakesAwayTheGrantOfTheSameUserOrRole() {
		java.util.Set<String> drop = java.util.Set.of("ALTER DELETE", "ALTER TABLE", "ALTER", "ALL");
		// ClickHouse shows a partial revoke as a REVOKE line after the GRANT
		assertFalse(ClickHousePartitionApplySupport.sourceHasPrivilege(
				List.of("GRANT ALL ON *.* TO u", "REVOKE ALTER DELETE ON analytics.events FROM u"), "analytics",
				"events", drop));
		assertFalse(ClickHousePartitionApplySupport.sourceHasPrivilege(
				List.of("GRANT ALTER DELETE ON analytics.* TO u", "REVOKE ALTER DELETE ON analytics.events FROM u"),
				"analytics", "events", drop));
		// a revoke on another table, or of the grant option only, keeps the privilege
		assertTrue(ClickHousePartitionApplySupport.sourceHasPrivilege(
				List.of("GRANT ALL ON *.* TO u", "REVOKE ALTER DELETE ON analytics.other FROM u"), "analytics",
				"events", drop));
		assertTrue(ClickHousePartitionApplySupport.sourceHasPrivilege(
				List.of("GRANT ALL ON *.* TO u WITH GRANT OPTION",
						"REVOKE GRANT OPTION FOR ALTER DELETE ON analytics.events FROM u"),
				"analytics", "events", drop));
		// a revoke of some columns leaves no whole table privilege
		assertFalse(ClickHousePartitionApplySupport.sourceHasPrivilege(
				List.of("GRANT SELECT ON analytics.events TO u", "REVOKE SELECT(secret) ON analytics.events FROM u"),
				"analytics", "events", java.util.Set.of("SELECT", "ALL")));
		assertTrue(ClickHousePartitionApplySupport.revokeMatchesPrivilege("REVOKE SELECT, ALTER DELETE ON *.* FROM u",
				"analytics", "events", drop));
	}

	@Test
	void checksMoveTargetCompatibilityStrictly() {
		Table src = moveTable("events", "ReplacingMergeTree",
				"ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id",
				"11111111-1111-1111-1111-111111111111");
		Table okDst = moveTable("events_arch", "ReplacingMergeTree",
				"ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id",
				"22222222-2222-2222-2222-222222222222");
		assertTrue(ClickHouseMoveCompatibility.checkCompatibility(src, okDst).isEmpty());

		// Engine argument mismatch
		Table noArgDst = moveTable("events_arch", "ReplacingMergeTree",
				"ReplacingMergeTree() PARTITION BY toYYYYMM(ts) ORDER BY id", "22222222-2222-2222-2222-222222222222");
		assertFalse(ClickHouseMoveCompatibility.checkCompatibility(src, noArgDst).isEmpty());

		// Target row-deleting TTL rejected
		Table ttlDst = moveTable("events_arch", "ReplacingMergeTree",
				"ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id TTL ts + toIntervalMonth(1)",
				"22222222-2222-2222-2222-222222222222");
		assertFalse(ClickHouseMoveCompatibility.checkCompatibility(src, ttlDst).isEmpty());

		// Target GROUP BY TTL (both 1 SET item and 2 SET items) rejected
		Table groupByOneDst = moveTable("events_arch", "ReplacingMergeTree",
				"ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id TTL ts + toIntervalMonth(1) GROUP BY id SET ver = max(ver)",
				"22222222-2222-2222-2222-222222222222");
		assertFalse(ClickHouseMoveCompatibility.checkCompatibility(src, groupByOneDst).isEmpty());

		Table groupByTwoDst = moveTable("events_arch", "ReplacingMergeTree",
				"ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id TTL ts + toIntervalMonth(1) GROUP BY id SET ver = max(ver), ts = max(ts)",
				"22222222-2222-2222-2222-222222222222");
		assertFalse(ClickHouseMoveCompatibility.checkCompatibility(src, groupByTwoDst).isEmpty());

		// Target column-level TTL rejected (including after a comment ending with
		// escaped backslash \\)
		Table colTtlDst = moveTable("events_arch", "ReplacingMergeTree",
				"ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id",
				"22222222-2222-2222-2222-222222222222");
		colTtlDst.setDefinition(
				"CREATE TABLE analytics.events_arch (`w` String COMMENT 'a\\\\', `ts` DateTime('UTC') TTL ts + toIntervalMonth(1)) ENGINE = ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id");
		assertFalse(ClickHouseMoveCompatibility.checkCompatibility(src, colTtlDst).isEmpty());

		// Table TTL with DELETE WHERE referencing 'TO DISK' string literal must still
		// be rejected
		Table deleteWhereLiteralDst = moveTable("events_arch", "ReplacingMergeTree",
				"ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id TTL ts + toIntervalMonth(1) DELETE WHERE v = 'TO DISK'",
				"22222222-2222-2222-2222-222222222222");
		assertFalse(ClickHouseMoveCompatibility.checkCompatibility(src, deleteWhereLiteralDst).isEmpty());

		// Non-deleting TTL (TO VOLUME) allowed
		Table volTtlDst = moveTable("events_arch", "ReplacingMergeTree",
				"ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id TTL ts + toIntervalMonth(1) TO VOLUME 'cold'",
				"22222222-2222-2222-2222-222222222222");
		assertTrue(ClickHouseMoveCompatibility.checkCompatibility(src, volTtlDst).isEmpty());

		// Missing / zero UUID rejected
		Table zeroUuidDst = moveTable("events_arch", "ReplacingMergeTree",
				"ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id",
				ClickHousePartitionInspector.ZERO_UUID);
		assertFalse(ClickHouseMoveCompatibility.checkCompatibility(src, zeroUuidDst).isEmpty());

		// Extra skipping index on target rejected (exact match required for 24.8)
		Table extraIdxDst = moveTable("events_arch", "ReplacingMergeTree",
				"ReplacingMergeTree(ver) PARTITION BY toYYYYMM(ts) ORDER BY id",
				"22222222-2222-2222-2222-222222222222");
		dev.sqlapp.data.schemas.Index idx = new dev.sqlapp.data.schemas.Index("idx_extra");
		idx.getSpecifics().put("clickhouse.type", "minmax");
		idx.getSpecifics().put("clickhouse.granularity", "1");
		idx.setStatement("ts");
		extraIdxDst.getIndexes().add(idx);
		assertFalse(ClickHouseMoveCompatibility.checkCompatibility(src, extraIdxDst).isEmpty());
	}

	private static Table moveTable(String name, String engine, String engineFull, String uuid) {
		Table t = table(name, engine, "toYYYYMM(ts)", "ts", "DateTime('UTC')");
		t.getSpecifics().put("clickhouse.engine_full", engineFull);
		t.getSpecifics().put("clickhouse.sorting_key", "id");
		t.getSpecifics().put("clickhouse.primary_key", "id");
		t.getSpecifics().put("clickhouse.storage_policy", "default");
		t.getSpecifics().put(ClickHousePartitionInspector.TABLE_UUID_KEY, uuid);
		return t;
	}

	@Test
	void plansDropPartitionOnDailyTableWithMonthRetentionAndReportsZoneAliasMismatch() {
		Table table = table("events", "MergeTree", "toYYYYMMDD(ts)", "ts", "DateTime('UTC')");
		table.getSpecifics().put(ClickHousePartitionInspector.SERVER_TIME_ZONE_KEY, "UTC");
		table.getSpecifics().put(ClickHousePartitionInspector.ACTIVE_PARTITIONS_KEY,
				"20250331\t20250331\n20250401\t20250401\n20260415\t20260415");
		Catalog catalog = new Catalog();
		Schema schema = new Schema("analytics");
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);

		PartitionKey.Resolver resolver = new PartitionKey.Resolver() {
			@Override
			public PartitionKey resolve(Table parent) {
				return ClickHousePartitionKeys.recognize(parent, "UTC").key();
			}

			@Override
			public List<Instant> truncate(PartitionKey key, List<Instant> values) {
				return values;
			}
		};

		PartitionPolicy policy = new PartitionPolicy("events-daily-12m", "analytics", "events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), null, 12, null, PartitionExpiry.dropPartition(1));
		PartitionMaintenanceResult result = PartitionMaintenance.plan(catalog, List.of(policy),
				new PartitionPlanOptions(DIALECT, new PartitionEnvironment("ClickHouse", "25.8", null, "UTC"), NOW,
						null, resolver));
		PartitionPolicyResult pr = result.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, pr.status(), () -> pr.issues().toString());
		assertEquals(1, pr.plan().expiries().size());
		assertEquals("20250331", pr.plan().expiries().getFirst().name());
		assertEquals("ALTER TABLE `analytics`.`events` DROP PARTITION ID '20250331'",
				pr.plan().expiries().getFirst().sql().getFirst().getSqlText());

		// Time zone alias mismatch (UTC vs Etc/UTC) fails safely and shows both zone
		// names
		PartitionPolicy aliasPolicy = new PartitionPolicy("events-alias", "analytics", "events",
				PartitionInterval.MONTH, ZoneId.of("Etc/UTC"), null, 12, null, PartitionExpiry.dropPartition(1));
		PartitionMaintenanceResult aliasResult = PartitionMaintenance.plan(catalog, List.of(aliasPolicy),
				new PartitionPlanOptions(DIALECT, new PartitionEnvironment("ClickHouse", "25.8", null, "UTC"), NOW,
						null, resolver));
		var issue = aliasResult.results().getFirst().issues().stream()
				.filter(i -> i.code() == Code.KEY_TIME_ZONE_MISMATCH).findFirst().orElseThrow();
		assertTrue(issue.message().contains("UTC") && issue.message().contains("Etc/UTC"), issue.message());
	}

	private static Table table(String name, String engine, String partitionKey, String colName, String colType) {
		Table table = new Table(name);
		table.setSchemaName("analytics");
		table.getSpecifics().put("clickhouse.engine", engine);
		table.getSpecifics().put("clickhouse.partition_key", partitionKey);
		Column col = new Column(colName);
		dev.sqlapp.data.schemas.SchemaProperties.DATA_TYPE_NAME.setValue(col, colType);
		table.getColumns().add(col);
		return table;
	}
}
