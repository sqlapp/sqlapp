/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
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
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Code;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class Db2PartitionInitializeTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final Instant NOW = Instant.parse("2026-06-15T00:00:00Z");

	private static Catalog catalogWithEvents(DataType keyType) {
		Catalog catalog = new Catalog();
		Schema schema = new Schema("APP");
		Table table = new Table("EVENTS");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CREATED_AT").setDataType(keyType).setNotNull(true));
		table.setPrimaryKey("PK_EVENTS", table.getColumns().get("ID"), table.getColumns().get("CREATED_AT"));
		Index idx = new Index("IDX_EVENTS_CREATED");
		idx.getColumns().add(table.getColumns().get("CREATED_AT"));
		table.getIndexes().add(idx);
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		return catalog;
	}

	private static PartitionPlanOptions options() {
		PartitionEnvironment env = new PartitionEnvironment("DB2/LINUXX8664", "SQL11058",
				IdentifierLimit.bytes(Db2PartitionInspector.MAX_IDENTIFIER_BYTES, StandardCharsets.UTF_8));
		return new PartitionPlanOptions(DialectResolver.getInstance().getDialect("DB2", 11, 5), env, NOW, null, null,
				t -> EmptyTableCheck.ofEmpty());
	}

	@Test
	void plansTransactionalRecreateAndSwapForEmptyTable() {
		Catalog catalog = catalogWithEvents(DataType.DATE);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "CREATED_AT", LocalDateTime.of(2026, 5, 1, 0, 0), null);

		PartitionPolicyResult result = PartitionMaintenance.plan(catalog, List.of(policy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, result.status(), () -> result.issues().toString());
		assertNotNull(result.plan().initialization());
		assertEquals(3, result.plan().initialization().initialPartitions().size());
		List<String> sqls = result.plan().initialization().sql().stream().map(SqlOperation::getSqlText).toList();
		assertTrue(sqls.stream().anyMatch(s -> s.contains("CREATE TABLE") && s.contains("EVENTS_sqlapp_init_tmp")
				&& s.contains("PARTITION BY RANGE")), () -> sqls.toString());
		assertTrue(sqls.stream().anyMatch(s -> s.contains("DROP TABLE") && s.contains("EVENTS")),
				() -> sqls.toString());
		assertTrue(sqls.stream().anyMatch(s -> s.contains("RENAME TABLE") && s.contains("TO \"EVENTS\"")),
				() -> sqls.toString());
		assertTrue(sqls.stream().anyMatch(s -> s.contains("CREATE INDEX") && s.contains("IDX_EVENTS_CREATED")),
				() -> sqls.toString());
	}

	@Test
	void rejectsColumnOrganizedTableAndSubpartitionBy() {
		Catalog catalog = catalogWithEvents(DataType.DATE);
		catalog.getSchemas().get("APP").getTables().get("EVENTS").getSpecifics().put("TABLEORG", "C");
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "CREATED_AT", null, null);
		PartitionPolicyResult colOrg = PartitionMaintenance.plan(catalog, List.of(policy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, colOrg.status());

		Catalog rowCatalog = catalogWithEvents(DataType.DATE);
		PartitionPolicy subPolicy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "CREATED_AT", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "ID", 4));
		PartitionPolicyResult subResult = PartitionMaintenance.plan(rowCatalog, List.of(subPolicy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, subResult.status());
		assertTrue(subResult.issues().stream().anyMatch(i -> i.code() == Code.UNSUPPORTED_OPERATION));
	}
}
