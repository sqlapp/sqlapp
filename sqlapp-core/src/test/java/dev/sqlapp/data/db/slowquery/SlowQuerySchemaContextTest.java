/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQuerySchemaContext.StatementTables;
import dev.sqlapp.data.db.slowquery.SlowQuerySchemaContext.TableInfo;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Statistics;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;

class SlowQuerySchemaContextTest {

	private final Catalog catalog = new Catalog("shop");

	private Table table(String schema, String name, Long rows) {
		if (catalog.getSchemas().get(schema) == null) {
			catalog.getSchemas().add(new Schema(schema));
		}
		Table table = new Table(name);
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		if (rows != null) {
			Statistics.ROWS.setValue(table, rows);
		}
		catalog.getSchemas().get(schema).getTables().add(table);
		return table;
	}

	private StatementTables tables(SlowQuerySource source, String sql, SlowQueryModule module, String schema) {
		return context(source, sql, module, schema).statements().getFirst();
	}

	private SlowQuerySchemaContext context(SlowQuerySource source, String sql, SlowQueryModule module,
			String schema) {
		Instant now = Instant.parse("2026-12-27T00:00:00Z");
		SlowQueryStatement statement = new SlowQueryStatement("1", module, null, 1, 1, 1, null, null, null, null, null,
				null, null, null, null, null, StatementTextStatus.SHOWN, sql, "f", null, schema);
		return SlowQuerySchemaContext.create(new SlowQueryReport(SlowQueryReport.FORMAT_VERSION, "x", "1",
				new DatabaseIdentity("s", "1", "app"), now, source, Map.of(), SlowQueryAggregation.CUMULATIVE, null, now,
				null, true, List.of(), false, 1, 1.0, null, List.of(statement)), catalog);
	}

	@Test
	void resolvesNamesWithoutGuessing() {
		table("app", "Orders", null);
		table("old", "orders", null);
		table("app", "items", null);

		StatementTables plain = tables(SlowQuerySource.PG_STAT_STATEMENTS,
				"SELECT * FROM orders, ITEMS, old.orders, other.items, tmp", null, null);
		assertEquals(List.of("app.items", "old.orders"), plain.tables().stream().sorted().toList());
		assertEquals(List.of("other.items", "tmp"), plain.notFound());
		assertTrue(plain.ambiguous().isEmpty(), "the exact spelling decides");

		table("new", "orders", null);
		StatementTables ambiguous = tables(SlowQuerySource.PG_STAT_STATEMENTS, "SELECT * FROM orders", null, null);
		assertEquals("orders", ambiguous.ambiguous().getFirst().name());
		assertEquals(List.of("old.orders", "new.orders"), ambiguous.ambiguous().getFirst().candidates());

		// Sources that record the schema
		String sql = "SELECT * FROM orders";
		assertEquals(List.of("old.orders"), tables(SlowQuerySource.V_SQL, sql, null, "OLD").tables());
		assertEquals(List.of("new.orders"),
				tables(SlowQuerySource.QUERY_STORE, sql, new SlowQueryModule("new", "p", null), null).tables());
		assertEquals(List.of("app.Orders"),
				tables(SlowQuerySource.EVENTS_STATEMENTS_SUMMARY_BY_DIGEST, sql, null, null).tables());

		// Another database
		assertEquals(List.of("app.items"), tables(SlowQuerySource.QUERY_STORE, "SELECT * FROM shop.app.items", null, null).tables());
		assertEquals(List.of("hr.app.items"),
				tables(SlowQuerySource.QUERY_STORE, "SELECT * FROM hr.app.items", null, null).notFound());
	}

	@Test
	void findsTablesNamedLikeKeywordsOfDigests() {
		SlowQuerySource digest = SlowQuerySource.EVENTS_STATEMENTS_SUMMARY_BY_DIGEST;
		table("app", "user", null);
		table("app", "event", null);
		String sql = "SELECT ID FROM SYSTEM_USER JOIN EVENT `e` ON ID = ?";
		assertEquals(List.of("app.user", "app.event"), tables(digest, sql, null, null).tables());
		assertEquals(List.of("SYSTEM_USER"), tables(SlowQuerySource.V_SQL, sql, null, null).notFound());
		assertEquals(List.of("SYSTEM_USER"), tables(digest, "SELECT ? FROM `other` . SYSTEM_USER", null, null).notFound()
				.stream().map(name -> name.replace("other.", "")).toList());

		table("app", "system_user", null);
		assertEquals(List.of("app.system_user", "app.user"),
				tables(digest, sql, null, null).ambiguous().getFirst().candidates());
	}

	@Test
	void describesTables() {
		Table orders = table("app", "orders", 0L);
		orders.setPrimaryKey("pk", orders.getColumns().get("id"));
		orders.getIndexes().add("pk", orders.getColumns().get("id"));
		orders.getIndexes().add("ix", orders.getColumns().get("id"));
		orders.setPartitioning(new Partitioning());
		orders.getPartitioning().setPartitioningType(PartitioningType.Range);
		orders.getPartitioning().getPartitioningColumns().add("id");
		for (long rows : new long[] { 30, 12 }) {
			Partition partition = new Partition("p" + rows);
			Statistics.ROWS.setValue(partition, rows);
			orders.getPartitioning().getPartitions().add(partition);
		}
		table("app", "never_analyzed", -1L);
		catalog.getSchemas().get("app").getViews().add(new View("v"));

		Map<String, TableInfo> tables = context(SlowQuerySource.V_SQL, "SELECT * FROM orders, never_analyzed, v", null,
				null).tables();
		TableInfo info = tables.get("app.orders");
		assertEquals(42L, info.rows());
		assertEquals(List.of("id"), info.primaryKey());
		assertEquals(List.of("ix"), info.indexes().stream().map(i -> i.name()).toList());
		assertEquals(List.of("id"), info.partitionKey());
		assertEquals("Range", info.partitionType());
		assertNull(tables.get("app.never_analyzed").rows());
		assertEquals("VIEW", tables.get("app.v").type());
	}
}
