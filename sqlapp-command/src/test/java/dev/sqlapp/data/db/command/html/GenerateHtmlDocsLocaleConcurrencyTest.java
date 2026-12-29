/**
 * Copyright (C) 2007-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.command.html;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class GenerateHtmlDocsLocaleConcurrencyTest {

	@AfterEach
	void tearDown() {
		SqlappConfig.resetDefault();
	}

	private static Catalog sampleCatalog() {
		final Catalog catalog = new Catalog("demo");
		final Schema schema = new Schema("public");
		final Table table = new Table("orders");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		table.getColumns().add(new Column("amount").setDataType(DataType.DECIMAL));
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		return catalog;
	}

	@Test
	void concurrentMultiThreadedRunsIsolateLocalesAndShutdownOwnedExecutors(@TempDir final Path tempDir)
			throws Exception {
		final Path schemaXml = tempDir.resolve("catalog.xml");
		sampleCatalog().writeXml(schemaXml.toFile());

		final Path enDir = Files.createDirectories(tempDir.resolve("en"));
		final Path jaDir = Files.createDirectories(tempDir.resolve("ja"));

		final GenerateHtmlDocsCommand enCmd = new GenerateHtmlDocsCommand();
		enCmd.setTargetFile(schemaXml.toFile());
		enCmd.setOutputDirectory(enDir.toFile());
		enCmd.setMultiThread(true);
		enCmd.setLocale(Locale.ENGLISH);

		final GenerateHtmlDocsCommand jaCmd = new GenerateHtmlDocsCommand();
		jaCmd.setTargetFile(schemaXml.toFile());
		jaCmd.setOutputDirectory(jaDir.toFile());
		jaCmd.setMultiThread(true);
		jaCmd.setLocale(Locale.JAPANESE);

		final ExecutorService runner = Executors.newFixedThreadPool(2);
		final CyclicBarrier barrier = new CyclicBarrier(2);
		try {
			final Future<?> f1 = runner.submit(() -> {
				barrier.await();
				enCmd.run();
				return null;
			});
			final Future<?> f2 = runner.submit(() -> {
				barrier.await();
				jaCmd.run();
				return null;
			});
			f1.get();
			f2.get();
		} finally {
			runner.shutdownNow();
		}

		assertNull(enCmd.getExecutorService());
		assertNull(jaCmd.getExecutorService());

		final String enTablesHtml = Files.readString(enDir.resolve("tables.html"), StandardCharsets.UTF_8);
		final String jaTablesHtml = Files.readString(jaDir.resolve("tables.html"), StandardCharsets.UTF_8);
		assertTrue(enTablesHtml.contains("Tables"), enTablesHtml);
		assertFalse(enTablesHtml.contains("テーブル"), enTablesHtml);
		assertTrue(jaTablesHtml.contains("テーブル"), jaTablesHtml);

		final String enDetailHtml = Files.readString(enDir.resolve("tables/public_orders.html"), StandardCharsets.UTF_8);
		final String jaDetailHtml = Files.readString(jaDir.resolve("tables/public_orders.html"), StandardCharsets.UTF_8);
		assertTrue(enDetailHtml.contains("Columns"), enDetailHtml);
		assertFalse(enDetailHtml.contains("同梱ライブラリのライセンス"), enDetailHtml);
		assertTrue(jaDetailHtml.contains("同梱ライブラリのライセンス"), jaDetailHtml);
	}

	@Test
	void callerSuppliedExecutorServiceIsNotShutDown(@TempDir final Path tempDir) throws Exception {
		final Path schemaXml = tempDir.resolve("catalog.xml");
		sampleCatalog().writeXml(schemaXml.toFile());
		final Path outDir = Files.createDirectories(tempDir.resolve("out"));

		final ExecutorService callerPool = Executors.newFixedThreadPool(2);
		try {
			final GenerateHtmlDocsCommand cmd = new GenerateHtmlDocsCommand();
			cmd.setTargetFile(schemaXml.toFile());
			cmd.setOutputDirectory(outDir.toFile());
			cmd.setMultiThread(true);
			cmd.setExecutorService(callerPool);
			cmd.setLocale(Locale.ENGLISH);
			cmd.run();
			assertFalse(callerPool.isShutdown());
		} finally {
			callerPool.shutdownNow();
		}
	}

	@Test
	void unsupportedLocaleFallsBackToBaseBundleRegardlessOfJvmDefault(@TempDir final Path tempDir) throws Exception {
		final Locale originalDefault = Locale.getDefault();
		Locale.setDefault(Locale.JAPANESE);
		try {
			final Path schemaXml = tempDir.resolve("catalog.xml");
			sampleCatalog().writeXml(schemaXml.toFile());

			for (final Locale unsupported : List.of(Locale.ITALIAN, Locale.forLanguageTag("zh-TW"))) {
				final Path outDir = Files.createDirectories(tempDir.resolve(unsupported.toLanguageTag()));
				final GenerateHtmlDocsCommand cmd = new GenerateHtmlDocsCommand();
				cmd.setTargetFile(schemaXml.toFile());
				cmd.setOutputDirectory(outDir.toFile());
				cmd.setMultiThread(false);
				cmd.setLocale(unsupported);
				cmd.run();

				final String tablesHtml = Files.readString(outDir.resolve("tables.html"), StandardCharsets.UTF_8);
				assertTrue(tablesHtml.contains("Tables"), unsupported + ": " + tablesHtml);
				assertFalse(tablesHtml.contains("テーブル"), unsupported + ": " + tablesHtml);
			}

			final String zhCnTables = ScopedValue.where(HtmlUtils.ACTIVE_LOCALE, Locale.forLanguageTag("zh-CN"))
					.call(() -> HtmlUtils.getMessage("Tables"));
			assertEquals("表", zhCnTables);
		} finally {
			Locale.setDefault(originalDefault);
		}
	}

	@Test
	void erDiagramVirtualForeignKeyLabelFollowsLocale(@TempDir final Path tempDir) throws Exception {
		final Catalog catalog = new Catalog("demo");
		final Schema schema = new Schema("public");
		final Table customers = new Table("customers");
		final Column customerId = new Column("id").setDataType(DataType.INT);
		customers.getColumns().add(customerId);
		customers.setPrimaryKey(customerId);
		final Table orders = new Table("orders");
		final Column orderId = new Column("id").setDataType(DataType.INT);
		final Column orderCustomerId = new Column("customer_id").setDataType(DataType.INT);
		orders.getColumns().add(orderId);
		orders.getColumns().add(orderCustomerId);
		orders.setPrimaryKey(orderId);
		orders.getConstraints().addForeignKeyConstraint("fk_orders_customers", orderCustomerId, customerId)
				.setVirtual(true);
		schema.getTables().add(customers);
		schema.getTables().add(orders);
		catalog.getSchemas().add(schema);

		final Path schemaXml = tempDir.resolve("catalog.xml");
		catalog.writeXml(schemaXml.toFile());

		final Path enDir = Files.createDirectories(tempDir.resolve("en"));
		final GenerateHtmlDocsCommand enCmd = new GenerateHtmlDocsCommand();
		enCmd.setTargetFile(schemaXml.toFile());
		enCmd.setOutputDirectory(enDir.toFile());
		enCmd.setMultiThread(false);
		enCmd.setLocale(Locale.ENGLISH);
		enCmd.run();

		final Path jaDir = Files.createDirectories(tempDir.resolve("ja"));
		final GenerateHtmlDocsCommand jaCmd = new GenerateHtmlDocsCommand();
		jaCmd.setTargetFile(schemaXml.toFile());
		jaCmd.setOutputDirectory(jaDir.toFile());
		jaCmd.setMultiThread(false);
		jaCmd.setLocale(Locale.JAPANESE);
		jaCmd.run();

		for (final String diagram : List.of("_summary_relations_large.svg", "_summary_relations_small.svg",
				"public_orders.svg")) {
			final String enSvg = Files.readString(enDir.resolve("diagrams").resolve(diagram), StandardCharsets.UTF_8);
			final String jaSvg = Files.readString(jaDir.resolve("diagrams").resolve(diagram), StandardCharsets.UTF_8);
			assertTrue(enSvg.contains(">Virtual<"), diagram + ": " + enSvg);
			assertFalse(enSvg.contains(">仮想<"), diagram + ": " + enSvg);
			assertTrue(jaSvg.contains(">仮想<"), diagram + ": " + jaSvg);
			assertFalse(jaSvg.contains(">Virtual<"), diagram + ": " + jaSvg);
		}
	}
}
