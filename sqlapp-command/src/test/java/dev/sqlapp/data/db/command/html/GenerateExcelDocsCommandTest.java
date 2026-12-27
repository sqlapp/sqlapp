/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.html;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.io.FileInputStream;
import java.nio.file.Path;

import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;

class GenerateExcelDocsCommandTest {

	@TempDir
	Path tempDir;

	@Test
	void generatesOutputOnlyWorkbookWithDictionariesLinksAndGaps() throws Exception {
		final Catalog catalog = sampleCatalog();
		final File xmlFile = tempDir.resolve("schema.xml").toFile();
		catalog.writeXml(xmlFile);

		final File xlsxFile = tempDir.resolve("schema-docs.xlsx").toFile();
		final var command = new GenerateExcelDocsCommand();
		command.setTargetFile(xmlFile);
		command.setOutputFile(xlsxFile);
		command.run();

		assertTrue(xlsxFile.isFile());
		assertEquals(4, command.getWrittenRowsBySheet().get(GenerateExcelDocsCommand.SHEET_OBJECTS));
		assertEquals(5, command.getWrittenRowsBySheet().get(GenerateExcelDocsCommand.SHEET_COLUMNS));
		assertEquals(3, command.getWrittenRowsBySheet().get(GenerateExcelDocsCommand.SHEET_CONSTRAINTS));
		assertEquals(1, command.getWrittenRowsBySheet().get(GenerateExcelDocsCommand.SHEET_INDEXES));
		assertTrue(command.getTruncatedRowsBySheet().isEmpty());

		try (var in = new FileInputStream(xlsxFile); Workbook wb = new XSSFWorkbook(in)) {
			assertEquals(6, wb.getNumberOfSheets());
			assertNotNull(wb.getSheet(GenerateExcelDocsCommand.SHEET_SUMMARY));
			assertNotNull(wb.getSheet(GenerateExcelDocsCommand.SHEET_OBJECTS));
			assertNotNull(wb.getSheet(GenerateExcelDocsCommand.SHEET_COLUMNS));
			assertNotNull(wb.getSheet(GenerateExcelDocsCommand.SHEET_CONSTRAINTS));
			assertNotNull(wb.getSheet(GenerateExcelDocsCommand.SHEET_INDEXES));
			assertNotNull(wb.getSheet(GenerateExcelDocsCommand.SHEET_GAPS));

			// Shared cell styles keep style count small and avoid zip-bomb bloat.
			assertTrue(wb.getNumCellStyles() <= 16, "Unexpected style count: " + wb.getNumCellStyles());

			// Objects sheet links ORDERS to its first row in Columns.
			final Sheet objects = wb.getSheet(GenerateExcelDocsCommand.SHEET_OBJECTS);
			assertEquals("ORDERS", objects.getRow(1).getCell(2).getStringCellValue());
			assertNotNull(objects.getRow(1).getCell(2).getHyperlink());
			assertEquals("'Columns'!A2", objects.getRow(1).getCell(2).getHyperlink().getAddress());
			assertEquals("ORDER_ITEMS", objects.getRow(2).getCell(2).getStringCellValue());
			assertNotNull(objects.getRow(2).getCell(2).getHyperlink());
			assertEquals("'Columns'!A4", objects.getRow(2).getCell(2).getHyperlink().getAddress());

			// Columns sheet includes table and view columns.
			final Sheet columns = wb.getSheet(GenerateExcelDocsCommand.SHEET_COLUMNS);
			assertEquals("APP.ORDERS.ID", columns.getRow(1).getCell(4).getStringCellValue());
			assertEquals("YES", columns.getRow(1).getCell(10).getStringCellValue()); // PK
			assertEquals("YES", columns.getRow(1).getCell(11).getStringCellValue()); // Identity
			assertEquals("VIEW", columns.getRow(5).getCell(1).getStringCellValue());
			assertEquals("ACTIVE_ORDERS", columns.getRow(5).getCell(2).getStringCellValue());

			// Constraints sheet includes PK, FK, and CHECK.
			final Sheet constraints = wb.getSheet(GenerateExcelDocsCommand.SHEET_CONSTRAINTS);
			assertEquals("Enforced", constraints.getRow(0).getCell(11).getStringCellValue());
			assertEquals("Validated", constraints.getRow(0).getCell(12).getStringCellValue());
			assertEquals("No Inherit", constraints.getRow(0).getCell(13).getStringCellValue());
			assertEquals("PRIMARY KEY", constraints.getRow(1).getCell(4).getStringCellValue());
			assertEquals("CHECK", constraints.getRow(2).getCell(4).getStringCellValue());
			assertEquals("AMOUNT >= 0", constraints.getRow(2).getCell(10).getStringCellValue());
			assertEquals("NO", constraints.getRow(2).getCell(11).getStringCellValue());
			assertEquals("NO", constraints.getRow(2).getCell(12).getStringCellValue());
			assertEquals("YES", constraints.getRow(2).getCell(13).getStringCellValue());
			assertEquals("FOREIGN KEY", constraints.getRow(3).getCell(4).getStringCellValue());
			assertEquals("APP.ORDERS", constraints.getRow(3).getCell(6).getStringCellValue());
			assertEquals("Cascade", constraints.getRow(3).getCell(9).getStringCellValue());

			// Indexes sheet.
			final Sheet indexes = wb.getSheet(GenerateExcelDocsCommand.SHEET_INDEXES);
			assertEquals("IX_ORDERS_AMOUNT", indexes.getRow(1).getCell(2).getStringCellValue());
			assertEquals("NO", indexes.getRow(1).getCell(4).getStringCellValue());

			// Documentation Gaps sheet catches undocumented objects/columns (e.g. ORDER_ITEMS, AMOUNT).
			final Sheet gaps = wb.getSheet(GenerateExcelDocsCommand.SHEET_GAPS);
			assertTrue(gaps.getLastRowNum() >= 3);
		}
	}

	@Test
	void supportsOptionalSheetsAndRecordsTruncationExplicitly() throws Exception {
		final Catalog catalog = sampleCatalog();
		final File xlsxFile = tempDir.resolve("limited-docs.xlsx").toFile();
		final var command = new GenerateExcelDocsCommand();
		command.setCatalog(catalog);
		command.setOutputFile(xlsxFile);
		command.setIncludeViews(false);
		command.setIncludeDocumentationGaps(false);
		command.setMaxRowsPerSheet(2);
		command.run();

		assertEquals(2, command.getWrittenRowsBySheet().get(GenerateExcelDocsCommand.SHEET_COLUMNS));
		assertEquals(2, command.getTruncatedRowsBySheet().get(GenerateExcelDocsCommand.SHEET_COLUMNS));

		try (var in = new FileInputStream(xlsxFile); Workbook wb = new XSSFWorkbook(in)) {
			assertEquals(5, wb.getNumberOfSheets());
			assertNull(wb.getSheet(GenerateExcelDocsCommand.SHEET_GAPS));
			final Sheet summary = wb.getSheet(GenerateExcelDocsCommand.SHEET_SUMMARY);
			boolean foundWarning = false;
			for (int i = 1; i <= summary.getLastRowNum(); i++) {
				if ("WARNING: Truncated Sheet".equals(summary.getRow(i).getCell(0).getStringCellValue())) {
					foundWarning = true;
					break;
				}
			}
			assertTrue(foundWarning, "Summary should explicitly record truncated sheets");
		}
	}

	@Test
	void validatesRequiredProperties() {
		final var command = new GenerateExcelDocsCommand();
		assertThrows(CommandException.class, command::run);

		command.setCatalog(new Catalog("test"));
		assertThrows(CommandException.class, command::run);

		command.setOutputFile(tempDir.resolve("out.xlsx").toFile());
		command.setMaxRowsPerSheet(0);
		assertThrows(CommandException.class, command::run);
	}

	private static Catalog sampleCatalog() {
		final var catalog = new Catalog("SALES");
		catalog.setProductName("PostgreSQL");
		catalog.setProductMajorVersion(18);
		catalog.setProductMinorVersion(0);
		final var schema = new Schema("APP");
		catalog.getSchemas().add(schema);

		final var orders = new Table("ORDERS");
		orders.setDisplayName("Orders");
		orders.setRemarks("Customer orders");
		final var orderId = new Column("ID").setDataType(DataType.BIGINT).setNotNull(true).setIdentity(true);
		orderId.setDisplayName("Order ID");
		orderId.setRemarks("Surrogate key");
		final var amount = new Column("AMOUNT").setDataType(DataType.DECIMAL).setLength(12).setScale(2)
				.setDefaultValue("0");
		orders.getColumns().add(orderId);
		orders.getColumns().add(amount);
		orders.setPrimaryKey("PK_ORDERS", orderId);
		orders.getConstraints().addCheckConstraint("CK_ORDERS_AMOUNT", "AMOUNT >= 0").setEnforced(false).setValidated(false).setNoInherit(true);
		orders.getIndexes().add(new Index("IX_ORDERS_AMOUNT", amount));
		schema.getTables().add(orders);

		final var items = new Table("ORDER_ITEMS");
		final var itemId = new Column("ITEM_ID").setDataType(DataType.BIGINT).setNotNull(true);
		final var fkOrderId = new Column("ORDER_ID").setDataType(DataType.BIGINT).setNotNull(true);
		items.getColumns().add(itemId);
		items.getColumns().add(fkOrderId);
		items.getConstraints().addForeignKeyConstraint("FK_ITEMS_ORDERS", fkOrderId, orderId)
				.setDeleteRule(CascadeRule.Cascade);
		schema.getTables().add(items);

		final var view = new View("ACTIVE_ORDERS");
		view.getColumns().add(new Column("ID").setDataType(DataType.BIGINT));
		schema.getViews().add(view);

		schema.getSequences().add(new Sequence("ORDER_SEQ"));
		return catalog;
	}
}
