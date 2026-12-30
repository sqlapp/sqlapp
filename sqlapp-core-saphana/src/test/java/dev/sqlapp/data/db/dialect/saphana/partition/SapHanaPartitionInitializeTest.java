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
import dev.sqlapp.data.schemas.Schema;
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
	void rejectsRowTableAndSubpartitionBy() {
		Catalog rowCatalog = catalogWithEvents(DataType.DATE, TableDataStoreType.Row);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "CREATED_AT", null, null);
		PartitionPolicyResult rowResult = PartitionMaintenance.plan(rowCatalog, List.of(policy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, rowResult.status());

		Catalog colCatalog = catalogWithEvents(DataType.DATE, TableDataStoreType.Column);
		PartitionPolicy subPolicy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "CREATED_AT", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "ID", 4));
		PartitionPolicyResult subResult = PartitionMaintenance.plan(colCatalog, List.of(subPolicy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, subResult.status());
		assertTrue(subResult.issues().stream().anyMatch(i -> i.code() == Code.UNSUPPORTED_OPERATION));
	}
}
