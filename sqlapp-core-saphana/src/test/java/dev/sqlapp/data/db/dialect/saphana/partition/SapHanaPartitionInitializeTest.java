/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport.EmptyTableCheck;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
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
import dev.sqlapp.data.schemas.Table.TableDataStoreType;

class SapHanaPartitionInitializeTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final Instant NOW = Instant.parse("2026-06-15T00:00:00Z");

	private static Catalog catalogWithEvents(DataType keyType, TableDataStoreType storeType) {
		Catalog catalog = new Catalog();
		Schema schema = new Schema("APP");
		Table table = new Table("EVENTS");
		if (storeType != null) {
			table.setTableDataStoreType(storeType);
		}
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CREATED_AT").setDataType(keyType).setNotNull(true));
		table.setPrimaryKey("PK_EVENTS", table.getColumns().get("ID"), table.getColumns().get("CREATED_AT"));
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		return catalog;
	}

	private static PartitionPlanOptions options() {
		PartitionEnvironment env = new PartitionEnvironment("HDB", "2.00.070",
				IdentifierLimit.characters(SapHanaPartitionInspector.MAX_IDENTIFIER_CHARACTERS));
		return new PartitionPlanOptions(DialectResolver.getInstance().getDialect("HDB", 2, 0), env, NOW, null, null,
				t -> EmptyTableCheck.ofEmpty());
	}

	@Test
	void plansRangeInitializationWithAutoCommitWarning() {
		Catalog catalog = catalogWithEvents(DataType.DATE, TableDataStoreType.Column);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "CREATED_AT", LocalDateTime.of(2026, 5, 1, 0, 0), null);

		PartitionPolicyResult result = PartitionMaintenance.plan(catalog, List.of(policy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, result.status(), () -> result.issues().toString());
		assertNotNull(result.plan().initialization());
		assertEquals(3, result.plan().initialization().initialPartitions().size());
		String sql = result.plan().initialization().sql().getFirst().getSqlText();
		assertTrue(sql.contains("ALTER TABLE APP.EVENTS PARTITION BY RANGE (CREATED_AT)"), sql);
		assertTrue(sql.contains("PARTITION '2026-05-01' <= VALUES < '2026-06-01'"), sql);
		assertTrue(sql.contains("PARTITION '2026-07-01' <= VALUES < '2026-08-01'"), sql);
		assertTrue(result.issues().stream().anyMatch(
				i -> i.severity() == PartitionPlanIssue.Severity.WARNING && i.code() == Code.INITIALIZATION_BLOCKED),
				() -> result.issues().toString());
	}

	@Test
	void rejectsRowTableAndSupportsHashSubpartitioning() {
		Catalog rowCatalog = catalogWithEvents(DataType.DATE, TableDataStoreType.Row);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "CREATED_AT", null, null);
		PartitionPolicyResult rowResult = PartitionMaintenance.plan(rowCatalog, List.of(policy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, rowResult.status());

		Catalog colCatalog = catalogWithEvents(DataType.DATE, TableDataStoreType.Column);
		PartitionPolicy subPolicy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "CREATED_AT", LocalDateTime.of(2026, 5, 1, 0, 0),
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "ID", 4));
		PartitionPolicyResult subResult = PartitionMaintenance.plan(colCatalog, List.of(subPolicy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, subResult.status(), () -> subResult.issues().toString());
		String initSql = subResult.plan().initialization().sql().getFirst().getSqlText();
		assertTrue(initSql.contains("ALTER TABLE APP.EVENTS PARTITION BY RANGE (CREATED_AT)"), initSql);
		assertTrue(initSql.contains("(PARTITION '2026-05-01' <= VALUES < '2026-06-01') SUBPARTITION BY HASH (ID) PARTITIONS 4"),
				initSql);
		assertTrue(initSql.contains("(PARTITION '2026-07-01' <= VALUES < '2026-08-01') SUBPARTITION BY HASH (ID) PARTITIONS 4"),
				initSql);

		// Existing RANGE-HASH table supports ahead creation and verifies bucket count
		Table table = colCatalog.getSchemas().get("APP").getTables().get("EVENTS");
		Partitioning part = new Partitioning(PartitioningType.Range);
		part.getPartitioningColumns().add("CREATED_AT");
		part.setSubPartitioningType(PartitioningType.Hash);
		part.getSubPartitioningColumns().add("ID");
		Partition p202606 = new Partition("1").setLowValue("20260601").setHighValue("20260701")
				.setLowValueInclusive(true).setHighValueInclusive(false);
		for (int i = 0; i < 4; i++) {
			p202606.getSubPartitions().add(new SubPartition(String.valueOf(i + 1)));
		}
		part.getPartitions().add(p202606);
		table.setPartitioning(part);

		PartitionPolicyResult aheadRes = PartitionMaintenance.plan(colCatalog, List.of(subPolicy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, aheadRes.status(), () -> aheadRes.issues().toString());
		assertEquals(1, aheadRes.plan().creates().size());
		String aheadSql = aheadRes.plan().creates().getFirst().sql().getFirst().getSqlText();
		assertTrue(aheadSql.contains(
				"ALTER TABLE APP.EVENTS ADD PARTITION RANGE (CREATED_AT) ((PARTITION '2026-07-01' <= VALUES < '2026-08-01') SUBPARTITION BY HASH (ID) PARTITIONS 4)"),
				aheadSql);

		PartitionPolicy mismatchPolicy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "CREATED_AT", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "ID", 8));
		PartitionPolicyResult mismatchRes = PartitionMaintenance.plan(colCatalog, List.of(mismatchPolicy), options())
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, mismatchRes.status());
		assertTrue(mismatchRes.issues().stream().anyMatch(i -> i.code() == Code.KEY_MISMATCH),
				() -> mismatchRes.issues().toString());
	}

	@Test
	void rejectsMismatchedHashSubpartitionKeysAndCounts() {
		Table table = catalogWithEvents(DataType.DATE, TableDataStoreType.Column)
				.getSchemas().get("APP").getTables().get("EVENTS");
		Partitioning part = new Partitioning(PartitioningType.Range);
		part.getPartitioningColumns().add("CREATED_AT");
		part.setSubPartitioningType(PartitioningType.Hash);
		part.getSubPartitioningColumns().add("ID");
		part.setSubPartitionSize(4);
		table.setPartitioning(part);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "CREATED_AT", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "ID", 4));
		SapHanaPartitionInspector inspector = new SapHanaPartitionInspector();
		var key = SapHanaPartitionKeys.recognize(table, true).toPartitionKey();
		assertTrue(inspector.validateExistingPartitioning(table, policy, key).isEmpty());

		part.getSubPartitioningColumns().add("CREATED_AT");
		assertTrue(inspector.validateExistingPartitioning(table, policy, key).stream()
				.anyMatch(i -> i.code() == Code.KEY_MISMATCH));
		part.getSubPartitioningColumns().clear();
		part.getSubPartitioningColumns().addExpression("ID");
		assertTrue(inspector.validateExistingPartitioning(table, policy, key).stream()
				.anyMatch(i -> i.code() == Code.KEY_MISMATCH));
		part.getSubPartitioningColumns().clear();
		part.getSubPartitioningColumns().add("CREATED_AT");
		assertTrue(inspector.validateExistingPartitioning(table, policy, key).stream()
				.anyMatch(i -> i.code() == Code.KEY_MISMATCH));
		part.getSubPartitioningColumns().clear();
		part.getSubPartitioningColumns().add("ID");
		part.setSubPartitionSize(8);
		assertTrue(inspector.validateExistingPartitioning(table, policy, key).stream()
				.anyMatch(i -> i.code() == Code.KEY_MISMATCH));

		Partition first = new Partition("1");
		Partition second = new Partition("2");
		for (int i = 0; i < 4; i++) {
			first.getSubPartitions().add(new SubPartition(Integer.toString(i + 1)));
		}
		for (int i = 0; i < 8; i++) {
			second.getSubPartitions().add(new SubPartition(Integer.toString(i + 1)));
		}
		part.getPartitions().add(first);
		part.getPartitions().add(second);
		assertTrue(inspector.validateExistingPartitioning(table, policy, key).stream()
				.anyMatch(i -> i.code() == Code.KEY_MISMATCH && "2".equals(i.partitionName())));
	}
}
