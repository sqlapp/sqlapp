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
import dev.sqlapp.data.schemas.PublicSynonym;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Statistics;
import dev.sqlapp.data.schemas.Synonym;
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

	private void view(String schema, String name, String sql) {
		if (catalog.getSchemas().get(schema) == null) {
			catalog.getSchemas().add(new Schema(schema));
		}
		View view = new View(name);
		view.setStatement(sql);
		catalog.getSchemas().get(schema).getViews().add(view);
	}

	private void synonym(String schema, String name, String objectSchema, String object, String dbLink) {
		if (catalog.getSchemas().get(schema) == null) {
			catalog.getSchemas().add(new Schema(schema));
		}
		catalog.getSchemas().get(schema).getSynonyms()
				.add(new Synonym(name).setObjectSchemaName(objectSchema).setObjectName(object).setDbLinkName(dbLink));
	}

	@Test
	void followsSynonyms() {
		table("HR", "ORDERS", 5L);
		table("OLD", "ORDERS", null);
		synonym("APP", "ORDERS", "HR", "ORDERS", null);
		synonym("APP", "O2", "APP", "ORDERS", null);
		synonym("APP", "FAR", "HR", "ORDERS", "LINK");
		synonym("APP", "PAY", "PAYROLL", "SALARIES", null);
		synonym("APP", "LOOP1", "APP", "LOOP2", null);
		synonym("APP", "LOOP2", "APP", "LOOP1", null);

		StatementTables used = tables(SlowQuerySource.V_SQL, "SELECT * FROM orders, o2, far, pay, loop1", null, "APP");
		assertEquals(List.of("HR.ORDERS"), used.tables());
		assertEquals(List.of("far", "pay", "loop1"), used.notFound());
		assertTrue(used.ambiguous().isEmpty());
		assertEquals("HR.ORDERS", used.synonyms().get("orders"));
		assertEquals("HR.ORDERS", used.synonyms().get("o2"));
		assertEquals("HR.ORDERS@LINK", used.synonyms().get("far"));
		assertEquals("PAYROLL.SALARIES", used.synonyms().get("pay"));

		// Without the schema of the statement each of them is possible
		assertEquals(List.of("HR.ORDERS", "OLD.ORDERS"),
				tables(SlowQuerySource.V_SQL, "SELECT * FROM orders", null, null).ambiguous().getFirst().candidates());
	}

	@Test
	void followsPublicSynonymsAfterTheObjectsOfTheSchema() {
		table("HR", "ORDERS", null);
		table("OLD", "ORDERS", null);
		table("APP", "ITEMS", null);
		catalog.getPublicSynonyms().add(new PublicSynonym("ORDERS").setObjectSchemaName("HR").setObjectName("ORDERS"));
		catalog.getPublicSynonyms().add(new PublicSynonym("ITEMS").setObjectSchemaName("HR").setObjectName("ORDERS"));

		String sql = "SELECT * FROM orders";
		assertEquals(List.of("HR.ORDERS"), tables(SlowQuerySource.V_SQL, sql, null, "APP").tables());
		assertEquals(List.of("OLD.ORDERS"), tables(SlowQuerySource.V_SQL, sql, null, "OLD").tables());
		assertEquals(List.of("OLD.ORDERS"),
				tables(SlowQuerySource.V_SQL, "SELECT * FROM old.orders", null, "APP").tables());
		assertEquals(2, tables(SlowQuerySource.V_SQL, sql, null, null).ambiguous().getFirst().candidates().size());
		assertEquals(List.of("APP.ITEMS"),
				tables(SlowQuerySource.V_SQL, "SELECT * FROM items", null, "APP").tables());
	}

	@Test
	void followsSynonymsOfSqlServer() {
		table("dbo", "orders", null);
		table("dbo", "order.items", null);
		synonym("app", "s1", null, "[shop].[dbo].[orders]", null);
		synonym("app", "s2", null, "[orders]", null);
		synonym("app", "s3", null, "[dbo].[order.items]", null);
		synonym("app", "s4", null, "[hr].[dbo].[orders]", null);
		synonym("app", "s5", null, "[server1].[shop].[dbo].[orders]", null);
		synonym("app", "s6", null, "[shop]..[orders]", null);

		StatementTables used = tables(SlowQuerySource.QUERY_STORE,
				"SELECT * FROM app.s1, app.s2, app.s3, app.s4, app.s5, app.s6", null, null);
		assertEquals(List.of("dbo.orders", "dbo.order.items"),
				used.tables().stream().sorted(java.util.Comparator.reverseOrder()).toList());
		assertEquals(List.of("app.s4", "app.s5"), used.notFound());
		assertEquals("hr.dbo.orders", used.synonyms().get("app.s4"));
	}

	@Test
	void findsTheTablesBehindViews() {
		table("app", "orders", 5L);
		table("app", "items", null);
		table("old", "items", null);
		synonym("app", "syn", "old", "items", null);
		view("app", "v_inner", "SELECT 'x from secret' c FROM items /* JOIN commented */ WHERE 1 = 1");
		view("app", "v_outer", "SELECT * FROM v_inner JOIN orders o ON 1 = 1 JOIN syn ON 1 = 1 JOIN gone ON 1 = 1");
		view("app", "v_empty", null);
		// Earlier exports of MySQL have each view as a table as well
		table("app", "v_outer", null);
		view("app", "v_nested", "SELECT * FROM v_empty, orders");
		view("app", "v_loop", "SELECT * FROM v_loop");
		view("app", "v_const", "SELECT 1");
		View ddl = new View("v_ddl");
		ddl.setDefinition("CREATE OR REPLACE VIEW v_ddl (id, as_of) AS\nSELECT id, 1 FROM orders");
		catalog.getSchemas().get("app").getViews().add(ddl);

		SlowQuerySchemaContext context = context(SlowQuerySource.V_SQL,
				"SELECT * FROM v_outer, v_empty, v_nested, v_loop, v_const, v_ddl", null, "app");
		assertEquals(6, context.statements().getFirst().tables().size(), "the statement itself uses the views only");
		Map<String, TableInfo> tables = context.tables();
		assertEquals(List.of("app.items", "app.orders", "old.items"),
				tables.get("app.v_outer").baseTables().stream().sorted().toList());
		assertEquals("VIEW", tables.get("app.v_outer").type());
		assertEquals(List.of("gone"), tables.get("app.v_outer").baseTablesNotFound());
		assertEquals(5L, tables.get("app.orders").rows(), "the tables behind a view are described as well");
		assertTrue(tables.get("app.orders").baseTables().isEmpty());
		assertNull(tables.get("app.v_empty").baseTables(), "unknown is not the same as none");
		assertEquals(List.of("app.orders", "app.v_empty"),
				tables.get("app.v_nested").baseTables().stream().sorted().toList());
		assertEquals(List.of("app.v_loop"), tables.get("app.v_loop").baseTables());
		assertEquals(List.of(), tables.get("app.v_const").baseTables());
		assertEquals(List.of("app.orders"), tables.get("app.v_ddl").baseTables());

		// PostgreSQL leaves out the schema by the search path of the export
		assertEquals(List.of("items", "gone"), context(SlowQuerySource.PG_STAT_STATEMENTS, "SELECT * FROM v_outer", null,
				null).tables().get("app.v_outer").baseTablesNotFound(), "two schemas have items");
	}
}
