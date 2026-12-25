/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.partition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.vertica.Vertica25_1;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenanceResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.Table;

/** Unit tests for Vertica 25.1+ partition maintenance. */
class VerticaPartitionMaintenanceTest {

	private static final Dialect VERTICA_25_1 = DialectResolver.getInstance().getDialect("Vertica", 25, 1, 0);

	@Test
	void versionGateOnlyEnablesVertica25_1AndLater() {
		for (int[] oldVer : new int[][] { { 7, 2, 0 }, { 9, 0, 0 }, { 11, 1, 1 }, { 12, 0, 4 }, { 24, 1, 0 },
				{ 25, 0, 9 } }) {
			Dialect d = DialectResolver.getInstance().getDialect("Vertica", oldVer[0], oldVer[1], oldVer[2]);
			assertNull(d.createPartitionInspector(), "Expected null inspector for " + d);
			assertNull(d.createPartitionDdlFactory(), "Expected null DDL factory for " + d);
			assertNull(d.createPartitionApplySupport(), "Expected null apply support for " + d);
		}
		assertInstanceOf(Vertica25_1.class, VERTICA_25_1);
		assertInstanceOf(VerticaPartitionInspector.class, VERTICA_25_1.createPartitionInspector());
		assertInstanceOf(VerticaPartitionDdlFactory.class, VERTICA_25_1.createPartitionDdlFactory());
		assertInstanceOf(VerticaPartitionApplySupport.class, VERTICA_25_1.createPartitionApplySupport());

		assertFalse(VerticaPartitionApplySupport.isSupportedVersion(25, 0));
		assertTrue(VerticaPartitionApplySupport.isSupportedVersion(25, 1));
		assertTrue(VerticaPartitionApplySupport.isSupportedVersion(26, 0));
		assertTrue(VerticaPartitionApplySupport.isSupportedVersionString("Vertica Analytic Database v25.1.0-0"));
		assertFalse(VerticaPartitionApplySupport.isSupportedVersionString("Vertica Analytic Database v24.3.0-0"));
	}

	@Test
	void recognizesAllSupportedExpressionsAndParsesBounds() {
		// 1. date_trunc('month', events.ts)
		Table t1 = table("public", "events", "101", "date_trunc('month', events.ts)",
				col("ts", DataType.TIMESTAMP, "timestamp", false));
		var r1 = VerticaPartitionKeys.recognize(t1);
		assertEquals(PartitionInterval.MONTH, r1.key().unit());
		assertEquals(LocalDateTime.class, r1.key().valueClass());
		PartitionBound b1 = r1.parseBound("2025-01-01 00:00:00");
		assertEquals(LocalDateTime.of(2025, 1, 1, 0, 0), b1.lower().getFirst().value());
		assertEquals(LocalDateTime.of(2025, 2, 1, 0, 0), b1.upper().getFirst().value());

		// 2. date_trunc('hour', events.ts)
		Table t2 = table("public", "events", "102", "date_trunc('hour', events.ts)",
				col("ts", DataType.TIMESTAMP, "timestamp", false));
		var r2 = VerticaPartitionKeys.recognize(t2);
		assertEquals(PartitionInterval.HOUR, r2.key().unit());
		PartitionBound b2 = r2.parseBound("2025-01-15 13:00:00");
		assertEquals(LocalDateTime.of(2025, 1, 15, 13, 0), b2.lower().getFirst().value());
		assertEquals(LocalDateTime.of(2025, 1, 15, 14, 0), b2.upper().getFirst().value());

		// 3. ((date_part('year', events.ts) * 100) + date_part('month', events.ts))
		Table t3 = table("public", "events", "103",
				"((date_part('year', events.ts) * 100) + date_part('month', events.ts))",
				col("ts", DataType.TIMESTAMP, "timestamp", false));
		var r3 = VerticaPartitionKeys.recognize(t3);
		assertEquals(PartitionInterval.MONTH, r3.key().unit());
		PartitionBound b3 = r3.parseBound("202501");
		assertEquals(LocalDateTime.of(2025, 1, 1, 0, 0), b3.lower().getFirst().value());
		assertEquals(LocalDateTime.of(2025, 2, 1, 0, 0), b3.upper().getFirst().value());

		// 4. date_part('year', events.ts)
		Table t4 = table("public", "events", "104", "date_part('year', events.ts)",
				col("ts", DataType.TIMESTAMP, "timestamp", false));
		var r4 = VerticaPartitionKeys.recognize(t4);
		assertEquals(PartitionInterval.YEAR, r4.key().unit());
		PartitionBound b4 = r4.parseBound("2024");
		assertEquals(LocalDateTime.of(2024, 1, 1, 0, 0), b4.lower().getFirst().value());
		assertEquals(LocalDateTime.of(2025, 1, 1, 0, 0), b4.upper().getFirst().value());

		// 5. (events.ts)::date
		Table t5 = table("public", "events", "105", "(events.ts)::date",
				col("ts", DataType.TIMESTAMP, "timestamp", false));
		var r5 = VerticaPartitionKeys.recognize(t5);
		assertEquals(PartitionInterval.DAY, r5.key().unit());
		PartitionBound b5 = r5.parseBound("2025-03-10");
		assertEquals(LocalDateTime.of(2025, 3, 10, 0, 0), b5.lower().getFirst().value());
		assertEquals(LocalDateTime.of(2025, 3, 11, 0, 0), b5.upper().getFirst().value());

		// 6. Bare DATE column
		Table t6 = table("public", "events", "106", "events.d", col("d", DataType.DATE, "date", false));
		var r6 = VerticaPartitionKeys.recognize(t6);
		assertEquals(PartitionInterval.DAY, r6.key().unit());
		assertEquals(LocalDate.class, r6.key().valueClass());
		PartitionBound b6 = r6.parseBound("2025-03-10");
		assertEquals(LocalDate.of(2025, 3, 10), b6.lower().getFirst().value());
		assertEquals(LocalDate.of(2025, 3, 11), b6.upper().getFirst().value());

		// 7. TIMESTAMPTZ with explicit "timezone"('<zone>', col)
		Table t7 = table("public", "events", "107", "date_trunc('month', \"timezone\"('Asia/Tokyo', events.tstz))",
				col("tstz", DataType.TIMESTAMP_WITH_TIMEZONE, "timestamptz", false));
		var r7 = VerticaPartitionKeys.recognize(t7);
		assertEquals(PartitionInterval.MONTH, r7.key().unit());
		assertEquals(OffsetDateTime.class, r7.key().valueClass());
		assertEquals(ZoneId.of("Asia/Tokyo"), r7.key().timeZone());
		PartitionBound b7 = r7.parseBound("2025-01-01 00:00:00");
		assertEquals(OffsetDateTime.parse("2025-01-01T00:00:00+09:00"), b7.lower().getFirst().value());
		assertEquals(OffsetDateTime.parse("2025-02-01T00:00:00+09:00"), b7.upper().getFirst().value());

		// 8. Quoted table & column identifiers with dots and embedded quotes
		Table t8 = table("My.Schema", "My.Tbl\"Q", "108", "date_trunc('day', \"My.Tbl\"\"Q\".\"My.Ts\")",
				col("My.Ts", DataType.TIMESTAMP, "timestamp", false));
		var r8 = VerticaPartitionKeys.recognize(t8);
		assertEquals("My.Ts", r8.key().columnName());
		assertEquals(PartitionInterval.DAY, r8.key().unit());

		// 9. YEAR(ts)*100 + MONTH(ts) normalized with ::int casts
		Table t9 = table("public", "events", "109",
				"(((date_part('year', events.ts))::int * 100) + (date_part('month', events.ts))::int)",
				col("ts", DataType.TIMESTAMP, "timestamp", false));
		var r9 = VerticaPartitionKeys.recognize(t9);
		assertEquals(PartitionInterval.MONTH, r9.key().unit());
		PartitionBound b9 = r9.parseBound("202502");
		assertEquals(LocalDateTime.of(2025, 2, 1, 0, 0), b9.lower().getFirst().value());
		assertEquals(LocalDateTime.of(2025, 3, 1, 0, 0), b9.upper().getFirst().value());

		// 10. YEAR(ts) normalized with ::int cast
		Table t10 = table("public", "events", "110", "(date_part('year', events.ts))::int",
				col("ts", DataType.TIMESTAMP, "timestamp", false));
		var r10 = VerticaPartitionKeys.recognize(t10);
		assertEquals(PartitionInterval.YEAR, r10.key().unit());
		PartitionBound b10 = r10.parseBound("2024");
		assertEquals(LocalDateTime.of(2024, 1, 1, 0, 0), b10.lower().getFirst().value());
		assertEquals(LocalDateTime.of(2025, 1, 1, 0, 0), b10.upper().getFirst().value());

		// 11. DATE column with EXTRACT(YEAR) / YEAR() / EXTRACT(YM) /
		// YEAR()*100+MONTH()
		// (Vertica wraps DATE columns in (events.d)::timestamp)
		for (String dateYearExpr : List.of("date_part('year', (events.d)::timestamp)",
				"(date_part('year', (events.d)::timestamp))::int")) {
			Table tdY = table("public", "events", "111", dateYearExpr, col("d", DataType.DATE, "date", false));
			var rdY = VerticaPartitionKeys.recognize(tdY);
			assertEquals(PartitionInterval.YEAR, rdY.key().unit());
			assertEquals(LocalDate.class, rdY.key().valueClass());
			PartitionBound bdY = rdY.parseBound("2024");
			assertEquals(LocalDate.of(2024, 1, 1), bdY.lower().getFirst().value());
			assertEquals(LocalDate.of(2025, 1, 1), bdY.upper().getFirst().value());
		}
		for (String dateYmExpr : List.of(
				"((date_part('year', (events.d)::timestamp) * 100) + date_part('month', (events.d)::timestamp))",
				"(((date_part('year', (events.d)::timestamp))::int * 100) + (date_part('month', (events.d)::timestamp))::int)")) {
			Table tdYm = table("public", "events", "112", dateYmExpr, col("d", DataType.DATE, "date", false));
			var rdYm = VerticaPartitionKeys.recognize(tdYm);
			assertEquals(PartitionInterval.MONTH, rdYm.key().unit());
			assertEquals(LocalDate.class, rdYm.key().valueClass());
			PartitionBound bdYm = rdYm.parseBound("202502");
			assertEquals(LocalDate.of(2025, 2, 1), bdYm.lower().getFirst().value());
			assertEquals(LocalDate.of(2025, 3, 1), bdYm.upper().getFirst().value());
		}

		// 12. TIMESTAMPTZ with AT TIME ZONE 'UTC' for EXTRACT(YEAR), YEAR(),
		// EXTRACT(YM), and YEAR()*100+MONTH()
		for (String tzYearExpr : List.of("date_part('year', \"timezone\"('UTC', events.tstz))",
				"(date_part('year', \"timezone\"('UTC', events.tstz)))::int")) {
			Table ttzY = table("public", "events", "113", tzYearExpr,
					col("tstz", DataType.TIMESTAMP_WITH_TIMEZONE, "timestamptz", false));
			var rtzY = VerticaPartitionKeys.recognize(ttzY);
			assertEquals(PartitionInterval.YEAR, rtzY.key().unit());
			assertEquals(OffsetDateTime.class, rtzY.key().valueClass());
			assertEquals(ZoneId.of("UTC"), rtzY.key().timeZone());
			PartitionBound btzY = rtzY.parseBound("2024");
			assertEquals(OffsetDateTime.parse("2024-01-01T00:00:00Z"), btzY.lower().getFirst().value());
			assertEquals(OffsetDateTime.parse("2025-01-01T00:00:00Z"), btzY.upper().getFirst().value());
		}
		for (String tzYmExpr : List.of(
				"((date_part('year', \"timezone\"('UTC', events.tstz)) * 100) + date_part('month', \"timezone\"('UTC', events.tstz)))",
				"(((date_part('year', \"timezone\"('UTC', events.tstz)))::int * 100) + (date_part('month', \"timezone\"('UTC', events.tstz)))::int)")) {
			Table ttzYm = table("public", "events", "114", tzYmExpr,
					col("tstz", DataType.TIMESTAMP_WITH_TIMEZONE, "timestamptz", false));
			var rtzYm = VerticaPartitionKeys.recognize(ttzYm);
			assertEquals(PartitionInterval.MONTH, rtzYm.key().unit());
			assertEquals(OffsetDateTime.class, rtzYm.key().valueClass());
			assertEquals(ZoneId.of("UTC"), rtzYm.key().timeZone());
			PartitionBound btzYm = rtzYm.parseBound("202502");
			assertEquals(OffsetDateTime.parse("2025-02-01T00:00:00Z"), btzYm.lower().getFirst().value());
			assertEquals(OffsetDateTime.parse("2025-03-01T00:00:00Z"), btzYm.upper().getFirst().value());
		}

		// ::timestamp cast is rejected on non-DATE columns (e.g. TIMESTAMPTZ)
		Table nonDateTsCast = table("public", "events", "115", "date_part('year', (events.tstz)::timestamp)",
				col("tstz", DataType.TIMESTAMP_WITH_TIMEZONE, "timestamptz", false));
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> VerticaPartitionKeys.recognize(nonDateTsCast));
	}

	@Test
	void rejectsBareTimestampTzAndGroupByAndEmptyPartitionKey() {
		// Bare TIMESTAMPTZ without timezone()
		Table bareTz = table("public", "events", "201", "date_trunc('month', events.tstz)",
				col("tstz", DataType.TIMESTAMP_WITH_TIMEZONE, "timestamptz", false));
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> VerticaPartitionKeys.recognize(bareTz));

		// Hierarchical GROUP BY partitioning
		Table grouped = table("public", "events", "202", "date_trunc('day', events.ts)",
				col("ts", DataType.TIMESTAMP, "timestamp", false));
		grouped.getSpecifics().put("PARTITION_GROUP_EXPRESSION", "CASE WHEN ... END");
		assertThrows(PartitionKey.UnsupportedKeyException.class, () -> VerticaPartitionKeys.recognize(grouped));

		// Empty partition_key (un-reorganized table) -> UNREADABLE_BOUND during
		// planning
		Table unReorg = table("public", "events", "203", "date_trunc('month', events.ts)",
				col("ts", DataType.TIMESTAMP, "timestamp", false));
		unReorg.getSpecifics().put(VerticaPartitionInspector.ACTIVE_PARTITIONS_KEY, "2025-01-01 00:00:00");
		unReorg.getSpecifics().put(VerticaPartitionInspector.HAS_EMPTY_PARTITION_KEY, "true");
		Catalog cat = catalogWith(unReorg);
		PartitionPolicy policy = new PartitionPolicy("v-unreorg", "public", "events", PartitionInterval.MONTH,
				ZoneId.of("UTC"), null, 2, null, PartitionExpiry.dropPartition(1));
		PartitionKey.Resolver offlineResolver = new PartitionKey.Resolver() {
			@Override
			public PartitionKey resolve(Table parent) {
				return VerticaPartitionKeys.recognize(parent).key();
			}

			@Override
			public List<Instant> truncate(PartitionKey key, List<Instant> values) {
				return List.of();
			}
		};
		PartitionMaintenanceResult res = PartitionMaintenance.plan(cat, List.of(policy), new PartitionPlanOptions(
				VERTICA_25_1, null, Instant.parse("2025-06-15T00:00:00Z"), null, offlineResolver));
		PartitionPolicyResult pr = res.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, pr.status());
		assertTrue(pr.issues().stream().anyMatch(i -> i.code() == PartitionPlanIssue.Code.UNREADABLE_BOUND),
				() -> pr.issues().toString());
	}

	@Test
	void generatesQuotedDdlWithForceSplitFalse() {
		PartitionDdlFactory ddl = VERTICA_25_1.createPartitionDdlFactory();
		assertTrue(ddl.usesInJvmRunLock());
		assertTrue(ddl.requiresNoTransaction(PartitionDdlFactory.DetachMode.NORMAL));

		Table src = table("My.Schema", "My.Src\"Q", "301", "date_trunc('month', \"My.Src\"\"Q\".ts)",
				col("ts", DataType.TIMESTAMP, "timestamp", false));
		Table dst = table("My.Schema", "My.Dst\"Q", "302", "date_trunc('month', \"My.Dst\"\"Q\".ts)",
				col("ts", DataType.TIMESTAMP, "timestamp", false));
		Table part = new Table("2025-01-01 00:00:00");

		String dropSql = ddl.dropPartition(src, part).getFirst().getSqlText();
		assertEquals(
				"SELECT DROP_PARTITIONS('\"My.Schema\".\"My.Src\"\"Q\"', '2025-01-01 00:00:00', '2025-01-01 00:00:00', false)",
				dropSql);

		String moveSql = ddl.movePartition(src, part, dst).getFirst().getSqlText();
		assertEquals(
				"SELECT MOVE_PARTITIONS_TO_TABLE('\"My.Schema\".\"My.Src\"\"Q\"', '2025-01-01 00:00:00', '2025-01-01 00:00:00', '\"My.Schema\".\"My.Dst\"\"Q\"', false)",
				moveSql);
	}

	@Test
	void parsesDropAndMoveReturnStrings() {
		assertTrue(VerticaPartitionApplySupport.isDropSuccess("Partition dropped"));
		assertFalse(VerticaPartitionApplySupport.isDropSuccess("Partition does not exist"));
		assertFalse(VerticaPartitionApplySupport.isDropSuccess(null));

		assertEquals(1, VerticaPartitionApplySupport
				.parseMovedPartitionCount("1 distinct partition values moved at epoch 123"));
		assertEquals(2, VerticaPartitionApplySupport
				.parseMovedPartitionCount("2 distinct partition values moved at epoch 456"));
		assertEquals(0, VerticaPartitionApplySupport.parseMovedPartitionCount("0 distinct partition values moved"));
		assertEquals(0, VerticaPartitionApplySupport.parseMovedPartitionCount(null));
	}

	@Test
	void checksMoveTargetCompatibilityAndQuotedTargetTableSplitting() {
		Table src = table("public", "events", "401", "date_trunc('month', events.ts)",
				col("id", DataType.BIGINT, "int", false), col("ts", DataType.TIMESTAMP, "timestamp", false));
		Table dstOk = table("public", "events_archive", "402", "date_trunc('month', events_archive.ts)",
				col("id", DataType.BIGINT, "int", false), col("ts", DataType.TIMESTAMP, "timestamp", false));
		assertTrue(VerticaMoveCompatibility.checkCompatibility(src, dstOk).isEmpty());

		// Missing target
		assertFalse(VerticaMoveCompatibility.checkCompatibility(src, null).isEmpty());

		// Different partition expression
		Table dstBadExpr = table("public", "events_archive", "403", "date_trunc('day', events_archive.ts)",
				col("id", DataType.BIGINT, "int", false), col("ts", DataType.TIMESTAMP, "timestamp", false));
		assertFalse(VerticaMoveCompatibility.checkCompatibility(src, dstBadExpr).isEmpty());

		// Different column nullability
		Table dstBadNull = table("public", "events_archive", "404", "date_trunc('month', events_archive.ts)",
				col("id", DataType.BIGINT, "int", true), col("ts", DataType.TIMESTAMP, "timestamp", false));
		assertFalse(VerticaMoveCompatibility.checkCompatibility(src, dstBadNull).isEmpty());

		// Quoted targetTable splitting
		assertArrayEquals(new String[] { "My.Schema", "My.Dst\"Q" },
				PartitionExpiry.splitTargetTable("public", "\"My.Schema\".\"My.Dst\"\"Q\""));
		assertArrayEquals(new String[] { "public", "My.Dst\"Q" },
				PartitionExpiry.splitTargetTable("public", "\"My.Dst\"\"Q\""));
		assertThrows(IllegalArgumentException.class, () -> PartitionExpiry.splitTargetTable("public", "x.y.z"));
		assertThrows(IllegalArgumentException.class, () -> PartitionExpiry.splitTargetTable("public", "\"unclosed"));
	}

	private static Table table(String schema, String name, String id, String partExpr, Column... cols) {
		Table t = new Table(name);
		t.setSchemaName(schema);
		t.setId(id);
		t.setDialect(VERTICA_25_1);
		t.getSpecifics().put("PARTITION_EXPRESSION", partExpr);
		for (Column c : cols) {
			t.getColumns().add(c);
		}
		return t;
	}

	@Test
	void dstFallbackOverlapHourCoversFullTwoHours() {
		Table table = table("public", "events_tz", "500", "DATE_TRUNC('hour', timezone('Europe/Berlin', ts))",
				col("ts", DataType.TIMESTAMP_WITH_TIMEZONE, "timestamptz", false));

		VerticaPartitionKeys.Resolved resolved = VerticaPartitionKeys.recognize(table);
		PartitionBound bound = resolved.parseBound("2026-10-25 02:00:00");
		OffsetDateTime lower = (OffsetDateTime) bound.lower().get(0).value();
		OffsetDateTime upper = (OffsetDateTime) bound.upper().get(0).value();
		assertEquals(OffsetDateTime.parse("2026-10-25T02:00+02:00"), lower);
		assertEquals(OffsetDateTime.parse("2026-10-25T03:00+01:00"), upper);
		assertEquals(7200L, Duration.between(lower, upper).getSeconds());
	}

	private static Column col(String name, DataType type, String typeName, boolean nullable) {
		Column c = new Column(name);
		c.setDataType(type);
		SchemaProperties.DATA_TYPE_NAME.setValue(c, typeName);
		c.setNullable(nullable);
		return c;
	}

	private static Catalog catalogWith(Table... tables) {
		Catalog cat = new Catalog();
		for (Table t : tables) {
			Schema s = cat.getSchemas().get(t.getSchemaName());
			if (s == null) {
				s = new Schema(t.getSchemaName());
				cat.getSchemas().add(s);
			}
			s.getTables().add(t);
		}
		return cat;
	}
}
