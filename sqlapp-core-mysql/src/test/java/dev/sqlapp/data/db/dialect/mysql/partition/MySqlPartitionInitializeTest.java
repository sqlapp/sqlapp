/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Code;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SubPartition;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Unit tests for MySQL empty-table partition initialization, {@code HASH}
 * subpartitioning, and {@code SUBPARTITIONS <count>} DDL generation.
 */
class MySqlPartitionInitializeTest {

	private static final Dialect MYSQL = DialectResolver.getInstance().getDialect("mysql", 8, 0, 36);
	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final Instant NOW = Instant.parse("2026-06-15T00:00:00Z");

	private static PartitionPlanOptions options() {
		return new PartitionPlanOptions(MYSQL,
				new PartitionEnvironment("MySQL", "8.0.36", IdentifierLimit.characters(64)), NOW, null, null,
				t -> PartitionApplySupport.EmptyTableCheck.ofEmpty());
	}

	private static Catalog catalog(Table table) {
		Catalog catalog = new Catalog("shop");
		catalog.setDialect(MYSQL);
		Schema schema = new Schema("shop");
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		return catalog;
	}

	private static Table plainEvents(String dateTypeName, boolean includeTenantInPk) {
		Table table = new Table("events");
		table.setSchemaName("shop");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		DataType dt = "timestamp".equalsIgnoreCase(dateTypeName) ? DataType.TIMESTAMP : DataType.DATETIME;
		Column created = new Column("created_at").setDataType(dt).setDataTypeName(dateTypeName).setNotNull(true);
		table.getColumns().add(created);
		Column tenant = new Column("tenant_id").setDataType(DataType.INT).setDataTypeName("int").setNotNull(true);
		table.getColumns().add(tenant);
		table.getSpecifics().put("ENGINE", "InnoDB");
		UniqueConstraint pk = includeTenantInPk
				? new UniqueConstraint("PRIMARY", true, table.getColumns().get("id"), created, tenant)
				: new UniqueConstraint("PRIMARY", true, table.getColumns().get("id"), created);
		table.getConstraints().add(pk);
		return table;
	}

	@Test
	void initializesDateTimeTableWithRangeColumnsAndHashSubpartitions() {
		Table table = plainEvents("datetime", true);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "created_at", LocalDateTime.of(2026, 5, 1, 0, 0),
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));

		PartitionPolicyResult res = PartitionMaintenance.plan(catalog(table), List.of(policy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, res.status(), () -> res.issues().toString());
		assertNotNull(res.plan().initialization());
		String sql = res.plan().initialization().sql().getFirst().getSqlText();
		assertTrue(sql.contains("ALTER TABLE `shop`.`events` PARTITION BY RANGE COLUMNS (`created_at`)"), sql);
		assertTrue(sql.contains("SUBPARTITION BY HASH (`tenant_id`) SUBPARTITIONS 4"), sql);
		assertTrue(sql.contains("PARTITION `events_p202605` VALUES LESS THAN ('2026-06-01 00:00:00')"), sql);
		assertTrue(sql.contains("PARTITION `events_p202606` VALUES LESS THAN ('2026-07-01 00:00:00')"), sql);
		assertTrue(sql.contains("PARTITION `events_p202607` VALUES LESS THAN ('2026-08-01 00:00:00')"), sql);
	}

	@Test
	void initializesTimestampTableWithUnixTimestamp() {
		Table table = plainEvents("timestamp", false);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH, TOKYO,
				0, null, null, null, null, null, null, "created_at", null, null);

		PartitionPolicyResult res = PartitionMaintenance.plan(catalog(table), List.of(policy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, res.status(), () -> res.issues().toString());
		String sql = res.plan().initialization().sql().getFirst().getSqlText();
		assertTrue(sql.contains("PARTITION BY RANGE (UNIX_TIMESTAMP(`created_at`))"), sql);
		assertTrue(sql.contains("PARTITION `events_p202606` VALUES LESS THAN ("), sql);
	}

	@Test
	void initializesNonIntegerSubpartitionColumnsWithKey() {
		// VARCHAR(36) -> SUBPARTITION BY KEY
		Table varcharTable = plainEvents("datetime", true);
		varcharTable.getColumns().get("tenant_id").setDataType(DataType.VARCHAR).setDataTypeName("varchar(36)");
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "created_at", LocalDateTime.of(2026, 5, 1, 0, 0),
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));

		PartitionPolicyResult r1 = PartitionMaintenance.plan(catalog(varcharTable), List.of(policy), options())
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, r1.status(), () -> r1.issues().toString());
		String sql1 = r1.plan().initialization().sql().getFirst().getSqlText();
		assertTrue(sql1.contains("SUBPARTITION BY KEY (`tenant_id`) SUBPARTITIONS 4"), sql1);

		// BINARY(16) -> SUBPARTITION BY KEY
		Table binaryTable = plainEvents("datetime", true);
		binaryTable.getColumns().get("tenant_id").setDataType(DataType.BINARY).setDataTypeName("binary(16)");
		PartitionPolicyResult r2 = PartitionMaintenance.plan(catalog(binaryTable), List.of(policy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, r2.status(), () -> r2.issues().toString());
		String sql2 = r2.plan().initialization().sql().getFirst().getSqlText();
		assertTrue(sql2.contains("SUBPARTITION BY KEY (`tenant_id`) SUBPARTITIONS 4"), sql2);
	}

	@Test
	void blocksMissingPkColumnForeignKeyFulltextAndUnsupportedSubpartitionTypes() {
		// PK missing tenant_id when subpartitionBy is set
		Table missingSub = plainEvents("datetime", false);
		PartitionPolicy subPolicy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult r1 = PartitionMaintenance.plan(catalog(missingSub), List.of(subPolicy), options())
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, r1.status());
		assertNull(r1.plan().initialization());
		assertTrue(r1.issues().stream().anyMatch(i -> i.code() == Code.INITIALIZATION_BLOCKED
				&& i.message().contains("tenant_id")), () -> r1.issues().toString());

		// TEXT, BLOB, JSON, GEOMETRY subpartition columns are rejected with UNSUPPORTED_KEY
		for (String[] unsupported : new String[][] { { "text", "CLOB" }, { "longtext", "CLOB" }, { "blob", "BLOB" },
				{ "json", "JSON" }, { "geometry", "GEOMETRY" } }) {
			Table badSub = plainEvents("datetime", true);
			badSub.getColumns().get("tenant_id").setDataType(DataType.valueOf(unsupported[1]))
					.setDataTypeName(unsupported[0]);
			PartitionPolicyResult res = PartitionMaintenance.plan(catalog(badSub), List.of(subPolicy), options())
					.results().getFirst();
			assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, res.status(),
					() -> unsupported[0] + ": " + res.issues());
			assertTrue(res.issues().stream().anyMatch(i -> i.code() == Code.UNSUPPORTED_KEY),
					() -> unsupported[0] + ": " + res.issues());
		}

		// Foreign key and FULLTEXT index blockers
		Table withBlockers = plainEvents("datetime", false);
		withBlockers.getConstraints().add(new ForeignKeyConstraint("fk_events_ref"));
		Index ft = new Index("ft_events");
		ft.setIndexType(IndexType.FullText);
		ft.getColumns().add(withBlockers.getColumns().get("id"));
		withBlockers.getIndexes().add(ft);
		PartitionPolicy plainPolicy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null, null);
		PartitionPolicyResult r3 = PartitionMaintenance.plan(catalog(withBlockers), List.of(plainPolicy), options())
				.results().getFirst();
		assertTrue(r3.issues().stream().filter(i -> i.code() == Code.INITIALIZATION_BLOCKED).count() >= 2,
				() -> r3.issues().toString());
	}

	@Test
	void supportsAheadCreationAndBucketCountVerificationOnSubpartitionedTable() {
		Table table = plainEvents("datetime", true);
		Partitioning part = new Partitioning();
		part.setPartitioningType(PartitioningType.RangeColumns);
		part.getPartitioningColumns().add("created_at");
		part.setSubPartitioningType(PartitioningType.Hash);
		part.getSubPartitioningColumns().add("tenant_id");
		Partition p202606 = new Partition("events_p202606").setHighValue("'2026-07-01 00:00:00'");
		for (int i = 0; i < 4; i++) {
			p202606.getSubPartitions().add(new SubPartition("events_p202606sp" + i));
		}
		part.getPartitions().add(p202606);
		table.setPartitioning(part);

		// Matching subpartitionBy (count=4) plans ahead creation for 2026-07
		PartitionPolicy matching = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult ok = PartitionMaintenance.plan(catalog(table), List.of(matching), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, ok.status(), () -> ok.issues().toString());
		assertEquals(1, ok.plan().creates().size());
		assertEquals("events_p202607", ok.plan().creates().getFirst().name());

		// Mismatched bucket count (count=8 vs actual 4) fails with KEY_MISMATCH
		PartitionPolicy wrongCount = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 8));
		PartitionPolicyResult bad = PartitionMaintenance.plan(catalog(table), List.of(wrongCount), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, bad.status());
		assertTrue(bad.issues().stream().anyMatch(i -> i.code() == Code.KEY_MISMATCH), () -> bad.issues().toString());
	}

	@Test
	void rejectsMultipleSubpartitionKeyColumnsAndExpressions() {
		Table table = plainEvents("datetime", true);
		Partitioning part = new Partitioning(PartitioningType.RangeColumns);
		part.getPartitioningColumns().add("created_at");
		part.setSubPartitioningType(PartitioningType.Key);
		part.getSubPartitioningColumns().add("tenant_id");
		part.setSubPartitionSize(4);
		table.setPartitioning(part);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		MySqlPartitionInspector inspector = new MySqlPartitionInspector();
		assertTrue(inspector.validateExistingPartitioning(table, policy, null).isEmpty());
		part.getSubPartitioningColumns().add("id");
		assertTrue(inspector.validateExistingPartitioning(table, policy, null).stream()
				.anyMatch(i -> i.code() == Code.KEY_MISMATCH));
		part.getSubPartitioningColumns().clear();
		part.getSubPartitioningColumns().addExpression("tenant_id");
		assertTrue(inspector.validateExistingPartitioning(table, policy, null).stream()
				.anyMatch(i -> i.code() == Code.KEY_MISMATCH));
	}

	@Test
	void supportsExistingKeySubpartitionedTableAndRejectsLinearKey() {
		Table table = plainEvents("datetime", true);
		table.getColumns().get("tenant_id").setDataType(DataType.VARCHAR).setDataTypeName("varchar(36)");
		Partitioning part = new Partitioning();
		part.setPartitioningType(PartitioningType.RangeColumns);
		part.getPartitioningColumns().add("created_at");
		part.setSubPartitioningType(PartitioningType.Key);
		part.getSubPartitioningColumns().add("tenant_id");
		Partition p202606 = new Partition("events_p202606").setHighValue("'2026-07-01 00:00:00'");
		for (int i = 0; i < 4; i++) {
			p202606.getSubPartitions().add(new SubPartition("events_p202606sp" + i));
		}
		part.getPartitions().add(p202606);
		table.setPartitioning(part);

		PartitionPolicy policy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult ok = PartitionMaintenance.plan(catalog(table), List.of(policy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, ok.status(), () -> ok.issues().toString());
		assertEquals(1, ok.plan().creates().size());
		assertEquals("events_p202607", ok.plan().creates().getFirst().name());
		String addSql = ok.plan().creates().getFirst().sql().getFirst().getSqlText();
		assertTrue(addSql.contains("ADD PARTITION (PARTITION `events_p202607` VALUES LESS THAN ('2026-08-01 00:00:00'))"),
				addSql);

		// LINEAR KEY remains unsupported
		part.setSubPartitioningType(PartitioningType.LinearKey);
		PartitionPolicyResult linearRes = PartitionMaintenance.plan(catalog(table), List.of(policy), options())
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, linearRes.status());
		assertTrue(linearRes.issues().stream().anyMatch(i -> i.code() == Code.KEY_MISMATCH),
				() -> linearRes.issues().toString());
	}

	@Test
	void plansDropPartitionForExpiredSubpartitionedPeriodAndRejectsDetach() {
		Table table = plainEvents("datetime", true);
		Partitioning part = new Partitioning();
		part.setPartitioningType(PartitioningType.RangeColumns);
		part.getPartitioningColumns().add("created_at");
		part.setSubPartitioningType(PartitioningType.Hash);
		part.getSubPartitioningColumns().add("tenant_id");
		Partition p202603 = new Partition("events_p202603").setHighValue("'2026-04-01 00:00:00'");
		Partition p202606 = new Partition("events_p202606").setHighValue("'2026-07-01 00:00:00'");
		for (int i = 0; i < 4; i++) {
			p202603.getSubPartitions().add(new SubPartition("events_p202603sp" + i));
			p202606.getSubPartitions().add(new SubPartition("events_p202606sp" + i));
		}
		part.getPartitions().add(p202603);
		part.getPartitions().add(p202606);
		table.setPartitioning(part);

		// DROP_PARTITION is planned for expired period on subpartitioned table
		PartitionPolicy dropPolicy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH,
				TOKYO, 0, 2, null, PartitionExpiry.dropPartition(1), null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult dropRes = PartitionMaintenance.plan(catalog(table), List.of(dropPolicy), options())
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, dropRes.status(), () -> dropRes.issues().toString());
		assertEquals(1, dropRes.plan().expiries().size());
		assertEquals("events_p202603", dropRes.plan().expiries().getFirst().name());
		assertEquals("ALTER TABLE `shop`.`events` DROP PARTITION `events_p202603`",
				dropRes.plan().expiries().getFirst().sql().getFirst().getSqlText());

		// DETACH on subpartitioned table is rejected and guides to DROP_PARTITION
		PartitionPolicy detachPolicy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH,
				TOKYO, 0, 2, null, new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1),
				null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult detachRes = PartitionMaintenance.plan(catalog(table), List.of(detachPolicy), options())
				.results().getFirst();
		assertTrue(detachRes.issues().stream().anyMatch(
				i -> i.code() == Code.UNSUPPORTED_OPERATION && i.message().contains("DROP_PARTITION")),
				() -> detachRes.issues().toString());
		assertTrue(detachRes.plan().expiries().isEmpty());
	}

	@Test
	void createPartitioningFactoryEmitsSubpartitionsCount() {
		Table table = plainEvents("datetime", true);
		table.setDialect(MYSQL);
		Partitioning part = new Partitioning();
		part.setPartitioningType(PartitioningType.RangeColumns);
		part.getPartitioningColumns().add("created_at");
		part.setSubPartitioningType(PartitioningType.Hash);
		part.getSubPartitioningColumns().add("tenant_id");
		part.setSubPartitionSize(4);
		part.getPartitions().add(new Partition("p0").setHighValue("'2026-07-01 00:00:00'"));
		table.setPartitioning(part);

		String ddl = MYSQL.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst().getSqlText();
		assertTrue(ddl.replaceAll("\\s+", " ").contains("SUBPARTITION BY HASH( tenant_id ) SUBPARTITIONS 4"), ddl);
	}
}
