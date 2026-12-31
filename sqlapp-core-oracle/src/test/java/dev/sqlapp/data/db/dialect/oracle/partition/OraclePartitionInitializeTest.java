/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.partition;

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
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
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

/**
 * Unit tests for Oracle 12.2+ empty-table partition initialization
 * ({@code MODIFY PARTITION BY RANGE}), {@code HASH} subpartitioning, implicit
 * commit warning, and {@code ahead} creation.
 */
class OraclePartitionInitializeTest {

	private static final Dialect ORACLE = DialectResolver.getInstance().getDialect("oracle", 18, 0, 0);
	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final Instant NOW = Instant.parse("2026-06-15T00:00:00Z");

	private static PartitionPlanOptions options() {
		return new PartitionPlanOptions(ORACLE,
				new PartitionEnvironment("Oracle", "19.0.0", IdentifierLimit.bytes(128, StandardCharsets.UTF_8)), NOW,
				null, null, t -> PartitionApplySupport.EmptyTableCheck.ofEmpty());
	}

	private static Catalog catalogWithEvents(DataType dateType) {
		Catalog catalog = new Catalog("orcl");
		catalog.setDialect(ORACLE);
		Schema schema = new Schema("APP");
		Table table = new Table("EVENTS");
		table.setSchemaName("APP");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true));
		table.getColumns().add(new Column("CREATED_AT").setDataType(dateType).setNotNull(true));
		table.getColumns().add(new Column("TENANT_ID").setDataType(DataType.VARCHAR).setLength(36).setNotNull(true));
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		return catalog;
	}

	@Test
	void generatesModifyPartitionByWithHashSubpartitionsAndImplicitCommitWarning() {
		Catalog catalog = catalogWithEvents(DataType.DATE);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "CREATED_AT", LocalDateTime.of(2026, 5, 1, 0, 0),
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "TENANT_ID", 4));

		PartitionPolicyResult res = PartitionMaintenance.plan(catalog, List.of(policy), options()).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, res.status(), () -> res.issues().toString());
		assertNotNull(res.plan().initialization());
		String sql = res.plan().initialization().sql().getFirst().getSqlText();
		assertTrue(sql.contains("ALTER TABLE APP.EVENTS MODIFY PARTITION BY RANGE (\"CREATED_AT\")")
				|| sql.contains("ALTER TABLE APP.EVENTS MODIFY PARTITION BY RANGE (CREATED_AT)"), sql);
		assertTrue(sql.contains("SUBPARTITION BY HASH (") && sql.contains("SUBPARTITIONS 4"), sql);
		assertTrue(sql.contains("TO_DATE('2026-06-01 00:00:00'"), sql);
		assertTrue(sql.contains("UPDATE INDEXES"), sql);
		// Implicit COMMIT caveat is surfaced as a WARNING
		assertTrue(res.issues().stream().anyMatch(i -> i.severity() == PartitionPlanIssue.Severity.WARNING
				&& i.message().contains("implicit COMMIT")), () -> res.issues().toString());
	}

	@Test
	void supportsAheadCreationAndVerifiesSubpartitionCountOnExistingTable() {
		Catalog catalog = catalogWithEvents(DataType.TIMESTAMP);
		Table table = catalog.getSchemas().get("APP").getTables().get("EVENTS");
		Partitioning part = new Partitioning();
		part.setPartitioningType(PartitioningType.Range);
		part.getPartitioningColumns().add("CREATED_AT");
		part.setSubPartitioningType(PartitioningType.Hash);
		part.getSubPartitioningColumns().add("TENANT_ID");
		Partition p202606 = new Partition("EVENTS_p202606").setHighValue("TIMESTAMP '2026-07-01 00:00:00'");
		for (int i = 0; i < 4; i++) {
			p202606.getSubPartitions().add(new SubPartition("SYS_SUBP" + i));
		}
		part.getPartitions().add(p202606);
		table.setPartitioning(part);

		PartitionPolicy matching = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "CREATED_AT", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "TENANT_ID", 4));
		PartitionPolicyResult ok = PartitionMaintenance.plan(catalog, List.of(matching), options()).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, ok.status(), () -> ok.issues().toString());
		assertEquals(1, ok.plan().creates().size());

		PartitionPolicy mismatch = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "CREATED_AT", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "TENANT_ID", 8));
		PartitionPolicyResult bad = PartitionMaintenance.plan(catalog, List.of(mismatch), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, bad.status());
		assertTrue(bad.issues().stream().anyMatch(i -> i.code() == Code.KEY_MISMATCH), () -> bad.issues().toString());
	}

	@Test
	void rejectsMultipleHashKeyColumnsAndDistinguishesQuotedIdentifiers() {
		Catalog catalog = catalogWithEvents(DataType.TIMESTAMP);
		Table table = catalog.getSchemas().get("APP").getTables().get("EVENTS");
		Partitioning part = new Partitioning(PartitioningType.Range);
		part.getPartitioningColumns().add("CREATED_AT");
		part.setSubPartitioningType(PartitioningType.Hash);
		part.getSubPartitioningColumns().add("TENANT_ID");
		part.setSubPartitionSize(4);
		table.setPartitioning(part);
		PartitionPolicy policy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				TOKYO, 1, null, null, null, null, null, null, "CREATED_AT", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "TENANT_ID", 4));
		OraclePartitionInspector inspector = new OraclePartitionInspector();
		assertTrue(inspector.validateExistingPartitioning(table, policy, null).isEmpty());
		part.getSubPartitioningColumns().add("ID");
		assertTrue(inspector.validateExistingPartitioning(table, policy, null).stream()
				.anyMatch(i -> i.code() == Code.KEY_MISMATCH));
		part.getSubPartitioningColumns().clear();
		part.getSubPartitioningColumns().addExpression("TENANT_ID");
		assertTrue(inspector.validateExistingPartitioning(table, policy, null).stream()
				.anyMatch(i -> i.code() == Code.KEY_MISMATCH));
		part.getSubPartitioningColumns().clear();
		part.getSubPartitioningColumns().add("tenant_id");
		table.getColumns().add(new Column("tenant_id").setDataType(DataType.INT));
		assertTrue(inspector.validateExistingPartitioning(table, policy, null).stream()
				.anyMatch(i -> i.code() == Code.KEY_MISMATCH));
	}

	@Test
	void plansDropPartitionForExpiredSubpartitionedPeriodAndRejectsDetach() {
		Catalog catalog = catalogWithEvents(DataType.TIMESTAMP);
		Table table = catalog.getSchemas().get("APP").getTables().get("EVENTS");
		Partitioning part = new Partitioning();
		part.setPartitioningType(PartitioningType.Range);
		part.getPartitioningColumns().add("CREATED_AT");
		part.setSubPartitioningType(PartitioningType.Hash);
		part.getSubPartitioningColumns().add("TENANT_ID");
		Partition p202603 = new Partition("EVENTS_p202603").setHighValue("TIMESTAMP '2026-04-01 00:00:00'");
		Partition p202606 = new Partition("EVENTS_p202606").setHighValue("TIMESTAMP '2026-07-01 00:00:00'");
		for (int i = 0; i < 4; i++) {
			p202603.getSubPartitions().add(new SubPartition("SYS_SUBP_OLD_" + i));
			p202606.getSubPartitions().add(new SubPartition("SYS_SUBP_CUR_" + i));
		}
		part.getPartitions().add(p202603);
		part.getPartitions().add(p202606);
		table.setPartitioning(part);

		PartitionPolicy dropPolicy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				TOKYO, 0, 2, null, PartitionExpiry.dropPartition(1), null, null, null, "CREATED_AT", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "TENANT_ID", 4));
		PartitionPolicyResult dropRes = PartitionMaintenance.plan(catalog, List.of(dropPolicy), options()).results()
				.getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, dropRes.status(), () -> dropRes.issues().toString());
		assertEquals(1, dropRes.plan().expiries().size());
		assertEquals("EVENTS_p202603", dropRes.plan().expiries().getFirst().name());
		String dropSql = dropRes.plan().expiries().getFirst().sql().getFirst().getSqlText();
		assertTrue(dropSql.contains("DROP PARTITION") && dropSql.contains("EVENTS_p202603")
				&& dropSql.contains("UPDATE INDEXES"), dropSql);

		PartitionPolicy detachPolicy = new PartitionPolicy("events-monthly", "APP", "EVENTS", PartitionInterval.MONTH,
				TOKYO, 0, 2, null, new PartitionExpiry(PartitionExpiry.Action.DETACH, PartitionExpiry.Mode.NORMAL, 1),
				null, null, null, "CREATED_AT", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "TENANT_ID", 4));
		PartitionPolicyResult detachRes = PartitionMaintenance.plan(catalog, List.of(detachPolicy), options()).results()
				.getFirst();
		assertTrue(detachRes.issues().stream().anyMatch(
				i -> i.code() == Code.UNSUPPORTED_OPERATION && i.message().contains("DROP_PARTITION")),
				() -> detachRes.issues().toString());
		assertTrue(detachRes.plan().expiries().isEmpty());
	}
}
