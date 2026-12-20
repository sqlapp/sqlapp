/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.jdbc.client.WriteEntities.Employee;

class ExcelImportTest {

	@TempDir
	Path directory;

	private Path save(final XSSFWorkbook book) throws Exception {
		final Path path = directory.resolve("input.xlsx");
		try (OutputStream output = Files.newOutputStream(path)) {
			book.write(output);
		}
		return path;
	}

	private FileImport settings(final Path path) {
		return new FileImport(null, path);
	}

	@Test
	void selectedHeaderSparseRowsZeroPaddingAndFormulaCache() throws Exception {
		try (var book = new XSSFWorkbook()) {
			book.createSheet("other").createRow(0).createCell(0).setCellValue("unused");
			final var sheet = book.createSheet("data");
			sheet.createRow(0).createCell(0).setCellValue("title");
			final var header = sheet.createRow(2);
			header.createCell(0).setCellValue("code");
			header.createCell(1).setCellValue("name");
			header.createCell(2).setCellValue("dept_id");
			final var row = sheet.createRow(4);
			final var padded = row.createCell(0);
			padded.setCellValue(12);
			final var style = book.createCellStyle();
			style.setDataFormat(book.createDataFormat().getFormat("00000"));
			padded.setCellStyle(style);
			row.createCell(2).setCellFormula("1+2");
			book.getCreationHelper().createFormulaEvaluator().evaluateAll();
			final Path path = save(book);
			try (var reader = new ExcelReader(settings(path).sheet("data").headerRow(3))) {
				assertEquals(new ImportReader.Line(3, List.of("code", "name", "dept_id")), reader.read());
				final var record = reader.read();
				assertEquals(5, record.number());
				final var cell = (ExcelReader.Cell) record.values().get(0);
				assertEquals("00012", cell.value(DataType.VARCHAR));
				assertEquals(new java.math.BigDecimal("12.0"), cell.value(DataType.INT));
				assertNull(record.values().get(1));
				assertEquals("3", ((ExcelReader.Cell) record.values().get(2)).value(DataType.VARCHAR));
				assertNull(reader.read());
				final String fingerprint = reader.fingerprint();
				try (var second = new ExcelReader(settings(path).sheet(1).headerRow(3))) {
					while (second.read() != null) {
					}
					assertEquals(fingerprint, second.fingerprint());
				}
			}
		}
	}

	@Test
	void datesUseWorkbookEpochAndTargetType() throws Exception {
		for (final boolean epoch1904 : List.of(false, true)) {
			try (var book = new XSSFWorkbook()) {
				book.getCTWorkbook().getWorkbookPr().setDate1904(epoch1904);
				final var sheet = book.createSheet();
				sheet.createRow(0).createCell(0).setCellValue("date");
				final var cell = sheet.createRow(1).createCell(0);
				cell.setCellValue(LocalDateTime.of(2026, 12, 20, 13, 14, 15));
				final var style = book.createCellStyle();
				style.setDataFormat(book.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
				cell.setCellStyle(style);
				try (var reader = new ExcelReader(settings(save(book)))) {
					reader.read();
					final var value = (ExcelReader.Cell) reader.read().values().getFirst();
					assertEquals("2026-12-20T13:14:15", value.value(DataType.DATE));
					assertEquals(java.time.LocalTime.of(13, 14, 15), value.value(DataType.TIME));
					assertEquals(LocalDateTime.of(2026, 12, 20, 13, 14, 15), value.value(DataType.TIMESTAMP));
				}
			}
		}
	}

	@Test
	void dateColumnsRefuseNonMidnightExcelTimes() throws Exception {
		final var table = new com.sqlapp.data.schemas.Table("t");
		final var column = new com.sqlapp.data.schemas.Column("day").setDataType(DataType.DATE);
		table.getColumns().add(column);
		final ImportValues values = new ImportValues(column, null, false);
		final var date = LocalDateTime.of(2026, 12, 20, 13, 14, 15);
		final var cell = new ExcelReader.Cell("1.5", "display", date);
		assertThrows(ImportValues.InvalidException.class, () -> values.put(table.newRow(), values.normalize(cell)));
		final var midnight = new ExcelReader.Cell("1", "display", date.toLocalDate().atStartOfDay());
		final var row = table.newRow();
		values.put(row, values.normalize(midnight));
		assertEquals(java.sql.Date.valueOf(date.toLocalDate()), row.get("day"));
	}

	@Test
	void missingSheetHeaderFormulaCacheAndErrorCellsFail() throws Exception {
		try (var book = new XSSFWorkbook()) {
			final var sheet = book.createSheet("data");
			sheet.createRow(0).createCell(0).setCellValue("code");
			final var formula = sheet.createRow(1).createCell(0);
			formula.setCellFormula("1+2");
			// A newly authored formula has no cached result.
			if (formula.getCTCell().isSetV())
				formula.getCTCell().unsetV();
			Path path = save(book);
			assertThrows(ImportReader.MalformedException.class, () -> new ExcelReader(settings(path).sheet("missing")));
			try (var reader = new ExcelReader(settings(path).headerRow(4))) {
				assertThrows(ImportReader.MalformedException.class, reader::read);
			}
			try (var reader = new ExcelReader(settings(path))) {
				reader.read();
				assertEquals(2, assertThrows(ImportReader.MalformedException.class, reader::read).line());
			}
			book.getCreationHelper().createFormulaEvaluator().evaluateAll();
			save(book);
			try (var reader = new ExcelReader(settings(path).rejectFormulas())) {
				reader.read();
				assertThrows(ImportReader.MalformedException.class, reader::read);
			}
			formula.setCellType(CellType.ERROR);
			formula.setCellErrorValue((byte) 7);
			save(book);
			try (var reader = new ExcelReader(settings(path))) {
				reader.read();
				assertThrows(ImportReader.MalformedException.class, reader::read);
			}
		}
		assertThrows(IllegalArgumentException.class, () -> settings(directory.resolve("x.xlsx")).sheet(-1));
		assertThrows(IllegalArgumentException.class, () -> settings(directory.resolve("x.xlsx")).headerRow(0));
	}

	@Test
	void largeStreamingWorkbookWithUniqueSharedStrings() throws Exception {
		final Path path = directory.resolve("large.xlsx");
		try (var book = new SXSSFWorkbook(new XSSFWorkbook(), 100, true, true)) {
			final var sheet = book.createSheet();
			sheet.createRow(0).createCell(0).setCellValue("code");
			for (int i = 1; i <= 50_000; i++)
				sheet.createRow(i).createCell(0).setCellValue("code-" + i);
			try (var output = Files.newOutputStream(path)) {
				book.write(output);
			}
		}
		try (var reader = new ExcelReader(settings(path))) {
			assertEquals(List.of("code"), reader.read().values());
			for (int i = 1; i <= 50_000; i++)
				assertEquals(List.of("code-" + i), reader.read().values());
			assertNull(reader.read());
			assertEquals(64, reader.fingerprint().length());
		}
	}

	@Test
	void typedNumbersAndDatesBypassTextPatternsButRetainRangeChecks() throws Exception {
		final var table = new com.sqlapp.data.schemas.Table("t");
		final var numberColumn = new com.sqlapp.data.schemas.Column("n").setDataType(DataType.DECIMAL).setLength(4)
				.setScale(2);
		final var dateColumn = new com.sqlapp.data.schemas.Column("d").setDataType(DataType.TIMESTAMP).setScale(3);
		table.getColumns().add(numberColumn);
		table.getColumns().add(dateColumn);
		final var numberRule = new InputSettings.ColumnRule();
		numberRule.numberFormat = "#,##0.00";
		final var dateRule = new InputSettings.ColumnRule();
		dateRule.dateFormat = "dd/MM/uuuu";
		final var numbers = new ImportValues(numberColumn, numberRule, false);
		final var dates = new ImportValues(dateColumn, dateRule, false);
		final var row = table.newRow();
		numbers.put(row, numbers.normalize(new ExcelReader.Cell("12.34", "12.3", null)));
		assertEquals(new java.math.BigDecimal("12.34"), row.get("n"));
		assertThrows(ImportValues.InvalidException.class,
				() -> numbers.put(row, numbers.normalize(new ExcelReader.Cell("12.345", "12.3", null))));
		final var time = LocalDateTime.of(2026, 12, 20, 1, 2, 3, 123_000_000);
		dates.put(row, dates.normalize(new ExcelReader.Cell("0", "date", time)));
		assertEquals(java.sql.Timestamp.valueOf(time), row.get("d"));
		assertThrows(ImportValues.InvalidException.class,
				() -> dates.put(row, dates.normalize(new ExcelReader.Cell("0", "date", time.plusNanos(1)))));
	}

	@Test
	void inlineEmptyStringsTrailingNullsAndFingerprintChanges() throws Exception {
		final Path path = directory.resolve("inline.xlsx");
		try (var book = new SXSSFWorkbook()) {
			final var sheet = book.createSheet();
			final var header = sheet.createRow(0);
			header.createCell(0).setCellValue("code");
			header.createCell(1).setCellValue("name");
			final var row = sheet.createRow(1);
			row.createCell(0).setCellValue("001");
			row.createCell(1).setCellValue("");
			sheet.createRow(2).createCell(0).setCellValue("002");
			sheet.createRow(3).createCell(5).setBlank();
			try (var output = Files.newOutputStream(path)) {
				book.write(output);
			}
		}
		String original;
		try (var reader = new ExcelReader(settings(path))) {
			reader.read();
			assertEquals(List.of("001", ""), reader.read().values());
			assertEquals(java.util.Arrays.asList("002", null), reader.read().values());
			assertNull(reader.read());
			original = reader.fingerprint();
		}
		try (var input = Files.newInputStream(path); var book = new XSSFWorkbook(input)) {
			book.getSheetAt(0).getRow(1).getCell(0).setCellValue("003");
			try (var output = Files.newOutputStream(directory.resolve("changed.xlsx"))) {
				book.write(output);
			}
		}
		try (var reader = new ExcelReader(settings(directory.resolve("changed.xlsx")))) {
			while (reader.read() != null) {
			}
			assertNotEquals(original, reader.fingerprint());
		}
	}

	@Test
	void facadeImportsAndValidationPreventsPartialWrites() throws Exception {
		final var database = TestDatabase.h2();
		try (var book = new XSSFWorkbook()) {
			final var catalog = WriteFixture.catalog();
			WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
			final var jdbc = SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class).build();
			final var sheet = book.createSheet();
			sheet.createRow(0).createCell(0).setCellValue("code");
			sheet.createRow(1).createCell(0).setCellValue("00123");
			Path path = save(book);
			assertEquals(1, jdbc.importFile(path).into(Employee.class).insert().getReadRows());
			assertEquals("00123", jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).single().getCode());
			sheet.getRow(1).getCell(0).setCellValue("other");
			sheet.createRow(2).createCell(0).setCellErrorValue((byte) 7);
			save(book);
			final var failure = assertThrows(ImportValidationException.class,
					() -> jdbc.importFile(path).into(Employee.class).insert());
			assertEquals(3, failure.getReport().getErrors().getFirst().line());
			assertEquals(1, jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).list().size());
			assertThrows(IllegalArgumentException.class,
					() -> jdbc.importFile(directory.resolve("x.csv")).into(Employee.class).headerRow(2).insert());
		} finally {
			database.shutdown();
		}
	}
}
