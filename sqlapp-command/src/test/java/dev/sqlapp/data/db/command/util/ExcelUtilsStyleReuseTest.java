package dev.sqlapp.data.db.command.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.time.LocalDate;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.schemas.rowiterator.DataFormat;

class ExcelUtilsStyleReuseTest {

	@TempDir
	File directory;

	/**
	 * A style per date cell made styles.xml so repetitive that Apache POI rejected
	 * the exported workbook as a zip bomb (about 2,000 date cells were enough).
	 */
	@Test
	void dateCellsShareOneStyleAndTheWorkbookPassesTheZipBombCheck() throws Exception {
		final File file = new File(directory, "dates.xlsx");
		final Converters converters = new Converters();
		try (Workbook workbook = new XSSFWorkbook(); FileOutputStream output = new FileOutputStream(file)) {
			final var sheet = workbook.createSheet("T");
			for (int i = 0; i < 5000; i++) {
				final var row = sheet.createRow(i);
				ExcelUtils.setCell(converters, workbook, row.createCell(0), LocalDate.of(2020, 1, 1).plusDays(i));
				ExcelUtils.setCell(converters, workbook, row.createCell(1), i);
			}
			assertTrue(workbook.getNumCellStyles() <= 2, "styles=" + workbook.getNumCellStyles());
			workbook.write(output);
		}
		try (Workbook workbook = ExcelUtils.openWorkbook(DataFormat.EXCEL, file, true)) {
			assertEquals(5000, workbook.getSheetAt(0).getPhysicalNumberOfRows());
		}
	}

	@Test
	void fontsAreReused() throws Exception {
		for (final Workbook workbook : new Workbook[] { new XSSFWorkbook(), new HSSFWorkbook() }) {
			try (workbook) {
				final int before = workbook.getNumberOfFonts();
				final Font first = ExcelUtils.getOrCreateFont(workbook, (short) 14, Font.COLOR_RED);
				for (int i = 0; i < 100; i++) {
					assertEquals(first.getIndex(),
							ExcelUtils.getOrCreateFont(workbook, (short) 14, Font.COLOR_RED).getIndex());
				}
				assertEquals(before + 1, workbook.getNumberOfFonts());
			}
		}
	}
}
