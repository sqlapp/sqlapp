/*
 * Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com>
 * This file is part of sqlapp-command, licensed under the GNU Lesser General
 * Public License, version 3 or later. See the repository LICENSE file.
 */
package dev.sqlapp.data.db.command.html;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class StorageTreeMapHtmlDocsTest {

	@TempDir
	Path tempDir;

	@Test
	void omitsStoragePageWhenNoSizeStatisticsExist() throws Exception {
		Catalog catalog = new Catalog("DB");
		Schema schema = new Schema("APP");
		Table table = new Table("ORDERS");
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT));
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);

		assertFalse(StorageTreeMapBuilder.hasSizeData(catalog));

		Path output = tempDir.resolve("no-stats");
		GenerateHtmlDocsCommand command = new GenerateHtmlDocsCommand();
		command.setCatalog(catalog);
		command.setOutputDirectory(output.toFile());
		command.setMultiThread(false);
		command.setLocale(Locale.ENGLISH);
		command.run();

		assertFalse(Files.exists(output.resolve("storage.html")));
		String indexHtml = Files.readString(output.resolve("index.html"));
		assertFalse(indexHtml.contains("storage.html"));
	}

	@Test
	void extractsSizesAndDerivesFragmentationAcrossDatabaseMetrics() {
		Catalog catalog = new Catalog("DB");
		Schema schema = new Schema("APP");

		// 1. Explicit fragmentation + per-index size & fragmentation (PostgreSQL/SQL Server style)
		Table orders = new Table("ORDERS");
		orders.setDisplayName("注文");
		Column id = new Column("ID").setDataType(DataType.BIGINT);
		orders.getColumns().add(id);
		orders.getStatistics().setDataBytes(1_000_000L).setRowCount(10_000L).setFragmentationPercent(42.5);
		Index idxOrders = new Index("IDX_ORDERS_ID", id);
		idxOrders.setDisplayName("注文ID索引");
		idxOrders.getStatistics().setDataBytes(400_000L).setFragmentationPercent(55.0);
		orders.getIndexes().add(idxOrders);
		schema.getTables().add(orders);

		// 2. MySQL style: DATA_LENGTH + INDEX_LENGTH + DATA_FREE
		Table customers = new Table("CUSTOMERS");
		customers.setDisplayName("顧客");
		customers.getColumns().add(new Column("ID").setDataType(DataType.BIGINT));
		customers.getStatistics().setDataBytes(600_000L).setIndexBytes(200_000L).put("DATA_FREE", 200_000L);
		schema.getTables().add(customers);

		// 3. PostgreSQL style: n_dead_tup + ROWS
		Table events = new Table("EVENTS");
		events.getColumns().add(new Column("ID").setDataType(DataType.BIGINT));
		events.getStatistics().setDataBytes(500_000L).setRowCount(750L).put("n_dead_tup", 250L);
		schema.getTables().add(events);

		// 4. SQL Server / generic allocated vs used on partitioned table
		Table logs = new Table("LOGS");
		logs.getColumns().add(new Column("ID").setDataType(DataType.BIGINT));
		logs.toPartitioning();
		Partition p1 = new Partition("P1");
		p1.getStatistics().setDataBytes(300_000L).setAllocatedBytes(400_000L);
		Partition p2 = new Partition("P2");
		p2.getStatistics().setDataBytes(100_000L).setAllocatedBytes(100_000L);
		logs.getPartitioning().getPartitions().add(p1);
		logs.getPartitioning().getPartitions().add(p2);
		schema.getTables().add(logs);

		// 5. No fragmentation info
		Table lookup = new Table("LOOKUP");
		lookup.getColumns().add(new Column("ID").setDataType(DataType.BIGINT));
		lookup.getStatistics().setDataBytes(50_000L);
		schema.getTables().add(lookup);

		catalog.getSchemas().add(schema);

		assertTrue(StorageTreeMapBuilder.hasSizeData(catalog));
		List<StorageTreeMapBuilder.StorageItem> items = StorageTreeMapBuilder.build(catalog);
		// 5 tables + 1 explicit index + 1 aggregate index for CUSTOMERS = 7 items
		assertEquals(7, items.size());

		// Sorted largest first: ORDERS (1,000,000) is first
		var ordersItem = items.get(0);
		assertEquals("table", ordersItem.kind());
		assertEquals("ORDERS", ordersItem.name());
		assertEquals("注文", ordersItem.logicalName());
		assertEquals(1_000_000L, ordersItem.bytes());
		assertEquals(42.5, ordersItem.fragmentation());
		assertEquals("FRAGMENTATION", ordersItem.fragmentationSource());
		assertEquals("tables/APP_ORDERS.html", ordersItem.url());

		var idxItem = items.stream().filter(i -> "IDX_ORDERS_ID".equals(i.name())).findFirst().orElseThrow();
		assertEquals("index", idxItem.kind());
		assertEquals("注文ID索引", idxItem.logicalName());
		assertEquals(400_000L, idxItem.bytes());
		assertEquals(55.0, idxItem.fragmentation());
		assertEquals("tables/APP_ORDERS.html", idxItem.url());
		assertFalse(idxItem.aggregateIndex());

		var customersItem = items.stream()
				.filter(i -> "table".equals(i.kind()) && "CUSTOMERS".equals(i.name())).findFirst().orElseThrow();
		assertEquals(20.0, customersItem.fragmentation());
		assertEquals("DATA_FREE", customersItem.fragmentationSource());

		var customersIdx = items.stream()
				.filter(i -> "index".equals(i.kind()) && "CUSTOMERS".equals(i.table())).findFirst().orElseThrow();
		assertTrue(customersIdx.aggregateIndex());
		assertEquals(200_000L, customersIdx.bytes());
		assertEquals(20.0, customersIdx.fragmentation());
		assertEquals("tables/APP_CUSTOMERS.html", customersIdx.url());

		var eventsItem = items.stream().filter(i -> "EVENTS".equals(i.name())).findFirst().orElseThrow();
		assertEquals(25.0, eventsItem.fragmentation());
		assertEquals("n_dead_tup", eventsItem.fragmentationSource());

		var logsItem = items.stream().filter(i -> "LOGS".equals(i.name())).findFirst().orElseThrow();
		assertEquals(400_000L, logsItem.bytes());
		assertEquals(20.0, logsItem.fragmentation());
		assertEquals("ALLOCATED_LENGTH", logsItem.fragmentationSource());

		var lookupItem = items.stream().filter(i -> "LOOKUP".equals(i.name())).findFirst().orElseThrow();
		assertNull(lookupItem.fragmentation());
	}

	@Test
	void generatesStorageTreeMapPageWithLogicalToggleFragmentationAndTableLinks() throws Exception {
		Catalog catalog = new Catalog("DB");
		Schema schema = new Schema("APP");

		Table orders = new Table("ORDERS");
		orders.setDisplayName("注文</script>");
		Column id = new Column("ID").setDataType(DataType.BIGINT);
		orders.getColumns().add(id);
		orders.getStatistics().setDataBytes(2_000_000L).setFragmentationPercent(35.0);
		Index idx = new Index("IDX_ORDERS_ID", id);
		idx.setDisplayName("注文索引");
		idx.getStatistics().setDataBytes(500_000L).setFragmentationPercent(5.0);
		orders.getIndexes().add(idx);
		schema.getTables().add(orders);
		catalog.getSchemas().add(schema);

		Path output = tempDir.resolve("ja-site");
		GenerateHtmlDocsCommand command = new GenerateHtmlDocsCommand();
		command.setCatalog(catalog);
		command.setOutputDirectory(output.toFile());
		command.setMultiThread(false);
		command.setLocale(Locale.JAPANESE);
		command.run();

		Path storageHtmlPath = output.resolve("storage.html");
		assertTrue(Files.isRegularFile(storageHtmlPath));
		assertTrue(Files.isRegularFile(output.resolve("tables/APP_ORDERS.html")));

		String indexHtml = Files.readString(output.resolve("index.html"));
		assertTrue(indexHtml.contains("storage.html"));
		assertTrue(indexHtml.contains("ストレージ"));

		String storageHtml = Files.readString(storageHtmlPath);
		assertTrue(storageHtml.contains("data-treemap-name-mode"));
		assertTrue(storageHtml.contains("物理名"));
		assertTrue(storageHtml.contains("論理名"));
		assertTrue(storageHtml.contains("断片化率"));
		assertTrue(storageHtml.contains("tables/APP_ORDERS.html"));
		assertTrue(storageHtml.contains("IDX_ORDERS_ID"));
		assertTrue(storageHtml.contains("注文索引"));
		assertTrue(storageHtml.contains("35.0"));
		// Escaped </script> inside JSON payload so it cannot break the script tag
		assertFalse(storageHtml.contains("注文</script>"));
		assertTrue(storageHtml.contains("注文<\\/script>"));
		// No external CDN references
		assertFalse(storageHtml.contains("https://"));
		assertFalse(storageHtml.contains("http://"));

		// Verify generated style includes treemap rules
		assertNotNull(storageHtml);
		assertTrue(storageHtml.contains(".treemap-tile"));
	}
}
