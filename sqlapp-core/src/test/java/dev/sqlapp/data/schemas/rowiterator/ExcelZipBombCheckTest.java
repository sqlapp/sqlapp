package dev.sqlapp.data.schemas.rowiterator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExcelZipBombCheckTest {

	@TempDir
	File directory;

	/**
	 * A workbook of an earlier sqlapp version, with a cell style for every date
	 * cell, fails with an actionable message; the process-wide zip bomb limit is
	 * not lowered.
	 */
	@Test
	void keepsTheZipBombCheckAndExplainsTheFailure() throws Exception {
		final File file = new File(directory, "legacy.xlsx");
		try (XSSFWorkbook workbook = new XSSFWorkbook(); FileOutputStream output = new FileOutputStream(file)) {
			final var sheet = workbook.createSheet("T");
			final short format = workbook.createDataFormat().getFormat("yyyy-mm-dd");
			for (int i = 0; i < 3000; i++) {
				final var style = workbook.createCellStyle();
				style.setDataFormat(format);
				final var cell = sheet.createRow(i).createCell(0);
				cell.setCellValue(i);
				cell.setCellStyle(style);
			}
			workbook.write(output);
		}
		final double ratio = ZipSecureFile.getMinInflateRatio();
		final IOException e = assertThrows(IOException.class, () -> DataFormat.EXCEL.openWorkbook(file).close());
		assertTrue(e.getMessage().contains("export it again"), e.getMessage());
		assertEquals(ratio, ZipSecureFile.getMinInflateRatio());
	}
}
