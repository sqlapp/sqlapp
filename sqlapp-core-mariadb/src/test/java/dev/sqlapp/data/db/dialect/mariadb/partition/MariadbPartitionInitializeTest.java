/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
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
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SubPartition;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Unit tests for MariaDB empty-table partition initialization and {@code HASH}
 * subpartitioning.
 */
class MariadbPartitionInitializeTest {

	private static final Dialect MARIADB = DialectResolver.getInstance().getDialect("mariadb", 11, 4, 0);
	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final Instant NOW = Instant.parse("2026-06-15T00:00:00Z");

	@Test
	void initializesTableAndSupportsAheadWithHashSubpartitions() {
		Catalog catalog = new Catalog("shop");
		catalog.setDialect(MARIADB);
		Schema schema = new Schema("shop");
		Table table = new Table("events");
		table.setSchemaName("shop");
		Column id = new Column("id").setDataType(DataType.BIGINT).setNotNull(true);
		Column created = new Column("created_at").setDataType(DataType.DATETIME).setDataTypeName("datetime")
				.setNotNull(true);
		Column tenant = new Column("tenant_id").setDataType(DataType.INT).setDataTypeName("int").setNotNull(true);
		table.getColumns().add(id);
		table.getColumns().add(created);
		table.getColumns().add(tenant);
		table.getConstraints().add(new UniqueConstraint("PRIMARY", true, id, created, tenant));
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);

		PartitionPolicy policy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPlanOptions opts = new PartitionPlanOptions(MARIADB,
				new PartitionEnvironment("MariaDB", "11.4.0", IdentifierLimit.characters(64)), NOW, null, null,
				t -> PartitionApplySupport.EmptyTableCheck.ofEmpty());

		PartitionPolicyResult initRes = PartitionMaintenance.plan(catalog, List.of(policy), opts).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, initRes.status(), () -> initRes.issues().toString());
		assertNotNull(initRes.plan().initialization());
		String initSql = initRes.plan().initialization().sql().getFirst().getSqlText();
		assertTrue(initSql.contains("PARTITION BY RANGE COLUMNS (`created_at`) SUBPARTITION BY HASH (`tenant_id`) SUBPARTITIONS 4"),
				initSql);

		// Subsequent ahead run on subpartitioned table omits ALGORITHM/LOCK on MariaDB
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

		PartitionPolicyResult aheadRes = PartitionMaintenance.plan(catalog, List.of(policy), opts).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, aheadRes.status(), () -> aheadRes.issues().toString());
		assertEquals(1, aheadRes.plan().creates().size());
		String aheadSql = aheadRes.plan().creates().getFirst().sql().getFirst().getSqlText();
		assertTrue(aheadSql.startsWith("ALTER TABLE `shop`.`events` ADD PARTITION ("), aheadSql);
		assertFalse(aheadSql.contains("ALGORITHM="), aheadSql);
	}

	@Test
	void initializesUuidSubpartitionColumnWithKeyAndAddsAheadPartition() {
		Catalog catalog = new Catalog("shop");
		catalog.setDialect(MARIADB);
		Schema schema = new Schema("shop");
		Table table = new Table("events");
		table.setSchemaName("shop");
		Column id = new Column("id").setDataType(DataType.BIGINT).setNotNull(true);
		Column created = new Column("created_at").setDataType(DataType.DATETIME).setDataTypeName("datetime")
				.setNotNull(true);
		Column tenant = new Column("tenant_id").setDataType(DataType.UUID).setDataTypeName("uuid").setNotNull(true);
		table.getColumns().add(id);
		table.getColumns().add(created);
		table.getColumns().add(tenant);
		table.getConstraints().add(new UniqueConstraint("PRIMARY", true, id, created, tenant));
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);

		PartitionPolicy policy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPlanOptions opts = new PartitionPlanOptions(MARIADB,
				new PartitionEnvironment("MariaDB", "11.4.0", IdentifierLimit.characters(64)), NOW, null, null,
				t -> PartitionApplySupport.EmptyTableCheck.ofEmpty());

		PartitionPolicyResult initRes = PartitionMaintenance.plan(catalog, List.of(policy), opts).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, initRes.status(), () -> initRes.issues().toString());
		String initSql = initRes.plan().initialization().sql().getFirst().getSqlText();
		assertTrue(initSql.contains(
				"PARTITION BY RANGE COLUMNS (`created_at`) SUBPARTITION BY KEY (`tenant_id`) SUBPARTITIONS 4"),
				initSql);

		// Existing KEY subpartitioned table supports ahead creation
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

		PartitionPolicyResult aheadRes = PartitionMaintenance.plan(catalog, List.of(policy), opts).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, aheadRes.status(), () -> aheadRes.issues().toString());
		assertEquals(1, aheadRes.plan().creates().size());
		String aheadSql = aheadRes.plan().creates().getFirst().sql().getFirst().getSqlText();
		assertTrue(aheadSql.startsWith("ALTER TABLE `shop`.`events` ADD PARTITION ("), aheadSql);
		assertFalse(aheadSql.contains("ALGORITHM="), aheadSql);

		// Expired KEY-subpartitioned period supports DROP_PARTITION and rejects DETACH
		Partition p202603 = new Partition("events_p202603").setHighValue("'2026-04-01 00:00:00'");
		for (int i = 0; i < 4; i++) {
			p202603.getSubPartitions().add(new SubPartition("events_p202603sp" + i));
		}
		part.getPartitions().add(0, p202603);
		PartitionPolicy dropPolicy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH,
				TOKYO, 0, 2, null, PartitionExpiry.dropPartition(1), null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult dropRes = PartitionMaintenance.plan(catalog, List.of(dropPolicy), opts).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, dropRes.status(), () -> dropRes.issues().toString());
		assertEquals(1, dropRes.plan().expiries().size());
		assertEquals("ALTER TABLE `shop`.`events` DROP PARTITION `events_p202603`",
				dropRes.plan().expiries().getFirst().sql().getFirst().getSqlText());

		PartitionPolicy detachPolicy = new PartitionPolicy("events-monthly", "shop", "events", PartitionInterval.MONTH,
				TOKYO, 0, 2, null, new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1),
				null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		PartitionPolicyResult detachRes = PartitionMaintenance.plan(catalog, List.of(detachPolicy), opts).results()
				.getFirst();
		assertTrue(detachRes.issues().stream().anyMatch(
				i -> i.code() == Code.UNSUPPORTED_OPERATION && i.message().contains("DROP_PARTITION")),
				() -> detachRes.issues().toString());
	}
}
