/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.partition;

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
import dev.sqlapp.data.db.dialect.sqlserver.resolver.SqlServerDialectResolver;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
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
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.PartitionFunction;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Unit tests for SQL Server empty-table partition initialization, dedicated
 * partition function/scheme naming, full clustered + non-clustered index
 * alignment, and {@code subpartitionBy} rejection.
 */
class SqlServerPartitionInitializeTest {

	private static final Dialect SQLSERVER = SqlServerDialectResolver.getInstance().getDialect(16, 0);
	private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
	private static final Instant NOW = Instant.parse("2026-06-15T00:00:00Z");

	private static PartitionPlanOptions options() {
		return new PartitionPlanOptions(SQLSERVER,
				new PartitionEnvironment("Microsoft SQL Server", "16.0.4150", IdentifierLimit.characters(128)), NOW,
				null, null, t -> PartitionApplySupport.EmptyTableCheck.ofEmpty());
	}

	private static Catalog catalogWithOrders(boolean includeKeyInPk, boolean clustered) {
		Catalog catalog = new Catalog("app");
		catalog.setDialect(SQLSERVER);
		Schema dbo = new Schema("dbo");
		Table orders = new Table("orders");
		orders.setSchemaName("dbo");
		Column id = new Column("id").setDataType(DataType.BIGINT).setNotNull(true);
		Column orderDate = new Column("order_date").setDataType(DataType.DATE).setDataTypeName("date").setNotNull(true);
		Column status = new Column("status").setDataType(DataType.VARCHAR).setLength(20);
		orders.getColumns().add(id);
		orders.getColumns().add(orderDate);
		orders.getColumns().add(status);
		if (clustered) {
			UniqueConstraint pk = includeKeyInPk
					? new UniqueConstraint("pk_orders", true, id, orderDate)
					: new UniqueConstraint("pk_orders", true, id);
			pk.setIndexType(IndexType.Clustered);
			orders.getConstraints().add(pk);
		}
		Index ixStatus = new Index("ix_orders_status");
		ixStatus.setIndexType(IndexType.BTree);
		ixStatus.getColumns().add(status);
		orders.getIndexes().add(ixStatus);
		dbo.getTables().add(orders);
		catalog.getSchemas().add(dbo);
		return catalog;
	}

	@Test
	void generatesDedicatedFunctionSchemeAndAlignsAllIndexes() {
		Catalog catalog = catalogWithOrders(true, true);
		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "dbo", "orders", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, "FG_DATA", "order_date", LocalDateTime.of(2026, 5, 1, 0, 0), null);

		PartitionPolicyResult res = PartitionMaintenance.plan(catalog, List.of(policy), options()).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.CHANGES, res.status(), () -> res.issues().toString());
		assertNotNull(res.plan().initialization());
		assertEquals(List.of("pf_dbo_orders", "ps_dbo_orders"), res.plan().initialization().auxiliaryObjects());

		List<String> sqls = res.plan().initialization().sql().stream().map(SqlOperation::getSqlText).toList();
		assertTrue(sqls.get(0).contains("CREATE PARTITION FUNCTION [pf_dbo_orders] (DATE) AS RANGE RIGHT FOR VALUES ("
				+ "'2026-05-01', '2026-06-01', '2026-07-01', '2026-08-01')"), sqls::toString);
		assertTrue(sqls.get(1).equals(
				"CREATE PARTITION SCHEME [ps_dbo_orders] AS PARTITION [pf_dbo_orders] ALL TO ([FG_DATA])"),
				sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("DROP CONSTRAINT [pk_orders]")), sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("ADD CONSTRAINT [pk_orders] PRIMARY KEY CLUSTERED")
				&& s.contains("ON [ps_dbo_orders]([order_date])")), sqls::toString);
		assertTrue(sqls.stream().anyMatch(s -> s.contains("CREATE NONCLUSTERED INDEX [ix_orders_status]")
				&& s.contains("WITH (DROP_EXISTING = ON) ON [ps_dbo_orders]([order_date])")), sqls::toString);
	}

	@Test
	void rejectsSubpartitionByAsUnsupportedOperation() {
		PartitionPolicy withSub = new PartitionPolicy("orders-monthly", "dbo", "orders", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "order_date", null,
				new SubpartitionPolicy(SubpartitionPolicy.Type.HASH, "id", 4));
		PartitionPolicyResult res = PartitionMaintenance
				.plan(catalogWithOrders(true, true), List.of(withSub), options()).results().getFirst();
		assertEquals(PartitionPolicyResult.Status.UNSUPPORTED, res.status());
		assertTrue(res.issues().stream().anyMatch(i -> i.code() == Code.UNSUPPORTED_OPERATION),
				() -> res.issues().toString());
	}

	@Test
	void blocksMissingKeyInPkHeapTableAndExistingFunctionNameCollision() {
		PartitionPolicy policy = new PartitionPolicy("orders-monthly", "dbo", "orders", PartitionInterval.MONTH, TOKYO,
				1, null, null, null, null, null, null, "order_date", null, null);

		// PK missing partition key column
		PartitionPolicyResult r1 = PartitionMaintenance.plan(catalogWithOrders(false, true), List.of(policy), options())
				.results().getFirst();
		assertEquals(PartitionPolicyResult.Status.VALIDATION_FAILED, r1.status());
		assertNull(r1.plan().initialization());
		assertTrue(r1.issues().stream().anyMatch(i -> i.code() == Code.INITIALIZATION_BLOCKED
				&& i.message().contains("order_date")), () -> r1.issues().toString());

		// Heap table (no clustered index/PK)
		PartitionPolicyResult r2 = PartitionMaintenance.plan(catalogWithOrders(false, false), List.of(policy), options())
				.results().getFirst();
		assertTrue(r2.issues().stream().anyMatch(i -> i.code() == Code.INITIALIZATION_BLOCKED
				&& i.message().contains("clustered")), () -> r2.issues().toString());

		// Existing partition function name collision
		Catalog colliding = catalogWithOrders(true, true);
		colliding.getPartitionFunctions().add(new PartitionFunction("pf_dbo_orders"));
		PartitionPolicyResult r3 = PartitionMaintenance.plan(colliding, List.of(policy), options()).results().getFirst();
		assertTrue(r3.issues().stream().anyMatch(i -> i.code() == Code.NAME_IN_USE
				&& "pf_dbo_orders".equals(i.partitionName())), () -> r3.issues().toString());
	}
}
