/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.rowiterator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class WorkbookSheetsTest {

	@ParameterizedTest
	@EnumSource(value = DataFormat.class, names = { "EXCEL", "EXCEL2003" })
	void keepsTheValuesOfAllSheets(final DataFormat format) throws IOException {
		final Map<String, List<List<?>>> sheets = new LinkedHashMap<>();
		sheets.put("users", List.of(List.of("id", "name"), Arrays.asList(1, null, true), List.of(1.5, "a")));
		sheets.put("empty", List.of());
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		WorkbookSheets.write(out, format, sheets);
		assertEquals(sheets, WorkbookSheets.read(new ByteArrayInputStream(out.toByteArray()), format));
	}

	@Test
	void evaluatesFormulasAndReadsDatesWithoutAZone() throws IOException {
		try (XSSFWorkbook workbook = new XSSFWorkbook()) {
			final var row = workbook.createSheet("s").createRow(3);
			row.createCell(0).setCellFormula("1+2");
			final var style = workbook.createCellStyle();
			style.setDataFormat((short) 22);
			final LocalDateTime time = LocalDateTime.of(2026, 1, 2, 3, 4, 5);
			row.createCell(2).setCellValue(time);
			row.getCell(2).setCellStyle(style);
			assertEquals(Map.of("s", List.of(Arrays.asList(3, null, time))), read(workbook));
			row.createCell(1).setCellFormula("1/0");
			assertTrue(assertThrows(IllegalArgumentException.class, () -> read(workbook)).getMessage().contains("s!B4"));
		}
	}

	private static Map<String, List<List<Object>>> read(final XSSFWorkbook workbook) throws IOException {
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		workbook.write(out);
		return WorkbookSheets.read(new ByteArrayInputStream(out.toByteArray()), DataFormat.EXCEL);
	}

	@Test
	void refusesWhatExcelCannotHold() {
		final var out = new ByteArrayOutputStream();
		assertThrows(IllegalArgumentException.class,
				() -> WorkbookSheets.write(out, DataFormat.EXCEL, Map.of("a".repeat(32), List.of())));
		assertThrows(IllegalArgumentException.class,
				() -> WorkbookSheets.write(out, DataFormat.EXCEL, Map.of("a/b", List.of())));
		assertThrows(IllegalArgumentException.class,
				() -> WorkbookSheets.write(out, DataFormat.CSV, Map.of("a", List.of())));
	}
}
