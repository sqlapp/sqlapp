/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.partition;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.purge.OceanBaseMySqlRowPurgeSupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Table;

class OceanBaseMySqlMaintenanceTest {

	private static Table rangeColumnsTable() {
		Table table = new Table("orders");
		table.setSchemaName("app");
		table.getColumns().add("id", c -> c.setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add("created", c -> c.setDataType(DataType.DATE).setNotNull(true));
		Partitioning partitioning = new Partitioning(PartitioningType.RangeColumns);
		partitioning.getPartitioningColumns().add(table.getColumns().get("created"));
		table.setPartitioning(partitioning);
		return table;
	}

	@Test
	void partitionDdlSupportsCreateRangeAndDropPartitionOnly() {
		OceanBaseMySqlPartitionDdlFactory factory = new OceanBaseMySqlPartitionDdlFactory();
		assertEquals(
				Set.of(PartitionOperation.CREATE_RANGE, PartitionOperation.DROP_PARTITION, PartitionOperation.INITIALIZE,
						PartitionOperation.INITIALIZE_HASH_SUBPARTITION),
				factory.supportedOperations());
		assertFalse(factory.finishesPendingDetaches());
		assertTrue(factory.upperBoundsOnly());
		assertFalse(factory.isCreateTransactional());

		Table parent = rangeColumnsTable();
		Table partition = new Table("orders_p202602");
		PartitionBound bound = PartitionBound.range(
				List.of(new PartitionBoundValue(PartitionBoundValue.Kind.VALUE, "2026-02-01", LocalDate.of(2026, 2, 1))),
				List.of(new PartitionBoundValue(PartitionBoundValue.Kind.VALUE, "2026-03-01", LocalDate.of(2026, 3, 1))),
				null);
		String addSql = factory.createPartition(parent, partition, bound).getFirst().getSqlText();
		assertEquals("ALTER TABLE `app`.`orders` ADD PARTITION (PARTITION `orders_p202602` VALUES LESS THAN ('2026-03-01'))",
				addSql);
		assertFalse(addSql.contains("ALGORITHM="), addSql);

		String dropSql = factory.dropPartition(parent, partition).getFirst().getSqlText();
		assertEquals("ALTER TABLE `app`.`orders` DROP PARTITION `orders_p202602`", dropSql);

		assertThrows(IllegalArgumentException.class,
				() -> factory.splitUnboundedPartition(parent, partition, bound, "pmax"));
		assertThrows(IllegalArgumentException.class,
				() -> factory.detachPartition(parent, partition, PartitionDdlFactory.DetachMode.NORMAL));
		assertThrows(IllegalArgumentException.class, () -> factory.archiveTable(partition, "archive"));
		assertThrows(IllegalArgumentException.class, () -> factory.dropTable(partition));
	}

	@Test
	void partitionApplySupportHandlesOceanBaseTimeoutsAndErrors() {
		OceanBaseMySqlPartitionApplySupport support = new OceanBaseMySqlPartitionApplySupport();
		assertNull(support.applyProblem(null));
		assertEquals(1000L, OceanBaseMySqlPartitionApplySupport.microseconds(Duration.ofNanos(1)));
		assertEquals(2_500_000L, OceanBaseMySqlPartitionApplySupport.microseconds(Duration.ofMillis(2500)));
		assertTrue(support.isValidSettingValue("-1"));
		assertTrue(support.isValidSettingValue("10000000"));
		assertFalse(support.isValidSettingValue("abc"));

		assertEquals(PartitionApplySupport.FailureKind.LOCK_TIMEOUT,
				support.classify(new SQLException("lock", "HY000", 1205)));
		assertEquals(PartitionApplySupport.FailureKind.LOCK_TIMEOUT,
				support.classify(new SQLException("ob lock", "HY000", 6003)));
		assertEquals(PartitionApplySupport.FailureKind.STATEMENT_TIMEOUT,
				support.classify(new SQLException("ob timeout", "HY000", 4012)));
		assertEquals(PartitionApplySupport.FailureKind.STATEMENT_TIMEOUT,
				support.classify(new SQLTimeoutException("jdbc timeout")));
	}

	@Test
	void rowPurgeSupportUsesOceanBaseStrategyWithoutBinlogSettings() {
		OceanBaseMySqlRowPurgeSupport support = new OceanBaseMySqlRowPurgeSupport(new OceanBaseMySql43());
		assertEquals("oceanbase-delete-limit", support.strategy().id());
		assertEquals(RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, support.strategy().identity());
		assertEquals(Map.of(), support.executionSettings(null, null));
		assertEquals(List.of(), support.executionIssues(Map.of(), null));

		assertEquals(RowPurgeSupport.FailureKind.LOCK_TIMEOUT,
				support.classify(new SQLException("lock", "HY000", 1205)));
		assertEquals(RowPurgeSupport.FailureKind.LOCK_TIMEOUT,
				support.classify(new SQLException("ob lock", "HY000", 6003)));
		assertEquals(RowPurgeSupport.FailureKind.DEADLOCK,
				support.classify(new SQLException("deadlock", "40001", 1213)));
		assertEquals(RowPurgeSupport.FailureKind.STATEMENT_TIMEOUT,
				support.classify(new SQLException("ob timeout", "HY000", 4012)));
		assertEquals(RowPurgeSupport.FailureKind.CONSTRAINT,
				support.classify(new SQLException("fk", "23000", 1451)));
	}

	@Test
	void supportsHashAndKeySubpartitionInitializationAndDropPartitionExpiryOnOceanBase() {
		var dialect = new OceanBaseMySql43();
		var catalog = new dev.sqlapp.data.schemas.Catalog("shop");
		catalog.setDialect(dialect);
		var schema = new dev.sqlapp.data.schemas.Schema("shop");
		var events = new Table("events");
		events.setSchemaName("shop");
		events.getColumns().add("id", c -> c.setDataType(DataType.BIGINT).setNotNull(true));
		events.getColumns().add("created_at",
				c -> c.setDataType(DataType.DATETIME).setDataTypeName("datetime").setNotNull(true));
		events.getColumns().add("tenant_id",
				c -> c.setDataType(DataType.VARCHAR).setDataTypeName("varchar(36)").setNotNull(true));
		events.setPrimaryKey("PRIMARY", events.getColumns().get("id"), events.getColumns().get("created_at"),
				events.getColumns().get("tenant_id"));
		schema.getTables().add(events);
		catalog.getSchemas().add(schema);

		var policy = new dev.sqlapp.data.db.maintenance.partition.PartitionPolicy("events-monthly", "shop", "events",
				dev.sqlapp.data.db.maintenance.partition.PartitionInterval.MONTH, java.time.ZoneId.of("UTC"), 1, null,
				null, null, null, null, null, "created_at", null,
				new dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy(
						dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		var opts = new dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions(dialect,
				new dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment("OceanBase", "4.3.0",
						dev.sqlapp.data.db.maintenance.partition.IdentifierLimit.characters(64)),
				java.time.Instant.parse("2026-06-15T00:00:00Z"), null, null,
				t -> dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.EmptyTableCheck.ofEmpty());
		var result = dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance.plan(catalog, List.of(policy), opts)
				.results().getFirst();
		assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult.Status.CHANGES, result.status(),
				() -> result.issues().toString());
		String initSql = result.plan().initialization().sql().getFirst().getSqlText();
		assertTrue(initSql.contains("SUBPARTITION BY KEY (`tenant_id`) SUBPARTITIONS 4"), initSql);

		// Existing KEY subpartitioned table supports ahead ADD PARTITION and DROP_PARTITION expiry
		Partitioning part = new Partitioning(PartitioningType.RangeColumns);
		part.getPartitioningColumns().add("created_at");
		part.setSubPartitioningType(PartitioningType.Key);
		part.getSubPartitioningColumns().add("tenant_id");
		var pOld = new dev.sqlapp.data.schemas.Partition("events_p202603").setHighValue("'2026-04-01 00:00:00'");
		var pCur = new dev.sqlapp.data.schemas.Partition("events_p202606").setHighValue("'2026-07-01 00:00:00'");
		for (int i = 0; i < 4; i++) {
			pOld.getSubPartitions().add(new dev.sqlapp.data.schemas.SubPartition("events_p202603sp" + i));
			pCur.getSubPartitions().add(new dev.sqlapp.data.schemas.SubPartition("events_p202606sp" + i));
		}
		part.getPartitions().add(pOld);
		part.getPartitions().add(pCur);
		events.setPartitioning(part);

		var dropPolicy = new dev.sqlapp.data.db.maintenance.partition.PartitionPolicy("events-monthly", "shop", "events",
				dev.sqlapp.data.db.maintenance.partition.PartitionInterval.MONTH, java.time.ZoneId.of("UTC"), 1, 2, null,
				dev.sqlapp.data.db.maintenance.partition.PartitionExpiry.dropPartition(1), null, null, null,
				"created_at", null, new dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy(
						dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy.Type.HASH, "tenant_id", 4));
		var dropRes = dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance
				.plan(catalog, List.of(dropPolicy), opts).results().getFirst();
		assertEquals(dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult.Status.CHANGES, dropRes.status(),
				() -> dropRes.issues().toString());
		assertEquals(1, dropRes.plan().creates().size());
		assertEquals(1, dropRes.plan().expiries().size());
		assertEquals("ALTER TABLE `shop`.`events` DROP PARTITION `events_p202603`",
				dropRes.plan().expiries().getFirst().sql().getFirst().getSqlText());
	}
}
