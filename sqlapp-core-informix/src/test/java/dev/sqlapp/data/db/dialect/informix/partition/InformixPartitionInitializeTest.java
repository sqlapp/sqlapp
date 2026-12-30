/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.partition;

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
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class InformixPartitionInitializeTest {

	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final Instant NOW = Instant.parse("2026-06-15T00:00:00Z");

	private static Catalog catalogWithEvents(DataType keyType) {
		Catalog catalog = new Catalog();
		Schema schema = new Schema("informix");
		Table table = new Table("events");
		table.setTableSpaceName("rootdbs");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("created_at").setDataType(keyType).setNotNull(true));
		table.setPrimaryKey("pk_events", table.getColumns().get("id"), table.getColumns().get("created_at"));
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		return catalog;
	}

	private static PartitionPlanOptions options() {
		PartitionEnvironment env = new PartitionEnvironment("Informix Dynamic Server", "14.10.FC10",
				IdentifierLimit.bytes(InformixPartitionInspector.MAX_IDENTIFIER_BYTES, StandardCharsets.UTF_8));
		return new PartitionPlanOptions(DialectResolver.getInstance().getDialect("Informix", 14, 10), env, NOW, null,
				null, t -> EmptyTableCheck.ofEmpty());
	}

	@Test
	void plansInitFragmentByExpressionForEmptyTable() {
		Catalog catalog = catalogWithEvents(DataType.DATE);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "informix", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", LocalDateTime.of(2026, 5, 1, 0, 0), null);

		PartitionPolicyResult result = PartitionMaintenance.plan(catalog, List.of(policy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, result.status(), () -> result.issues().toString());
		assertNotNull(result.plan().initialization());
		assertEquals(3, result.plan().initialization().initialPartitions().size());
		String sql = result.plan().initialization().sql().getFirst().getSqlText();
		assertTrue(sql.contains("ALTER FRAGMENT ON TABLE") && sql.contains("INIT FRAGMENT BY EXPRESSION"), sql);
		assertTrue(sql.contains("MDY(5, 1, 2026)") && sql.contains("MDY(6, 1, 2026)"), sql);
		assertTrue(sql.contains("IN \"rootdbs\""), sql);
	}

	@Test
	void rejectsSubpartitionByOnInformix() {
		Catalog catalog = catalogWithEvents(DataType.DATE);
		PartitionPolicy subPolicy = new PartitionPolicy("events-monthly", "informix", "events", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "created_at", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "id", 4));
		PartitionPolicyResult result = PartitionMaintenance.plan(catalog, List.of(subPolicy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, result.status());
		assertTrue(result.issues().stream().anyMatch(i -> i.code() == Code.UNSUPPORTED_OPERATION));
	}
}
