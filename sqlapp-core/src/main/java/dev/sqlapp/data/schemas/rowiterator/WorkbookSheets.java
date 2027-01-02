/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.rowiterator;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.CellValue;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.ss.util.WorkbookUtil;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * Reads and writes the cell values of all sheets of a small workbook, without
 * Apache POI types. The row iterators of {@link DataFormat} read the first sheet only.
 */
public final class WorkbookSheets {

	/** The longest sheet name that Excel accepts. */
	public static final int MAX_NAME_LENGTH = 31;

	private WorkbookSheets() {
	}

	/**
	 * Reads all sheets in their order. Rows without any value are left out, and so are
	 * empty cells at the end of a row; other empty cells are null. A value is a
	 * {@code String}, {@code Boolean}, {@code LocalDateTime}, {@code Integer},
	 * {@code Long} or {@code Double}. Formulas are evaluated.
	 *
	 * @throws IllegalArgumentException when a cell holds an error
	 */
	public static Map<String, List<List<Object>>> read(final InputStream in, final DataFormat format)
			throws IOException {
		final Map<String, List<List<Object>>> sheets = new LinkedHashMap<>();
		try (Workbook workbook = requireWorkbook(format).openWorkbook(in)) {
			final FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
			for (final Sheet sheet : workbook) {
				final List<List<Object>> rows = new ArrayList<>();
				for (final Row row : sheet) {
					final List<Object> values = values(row, evaluator);
					if (!values.isEmpty()) {
						rows.add(values);
					}
				}
				sheets.put(sheet.getSheetName(), rows);
			}
		}
		return sheets;
	}

	private static List<Object> values(final Row row, final FormulaEvaluator evaluator) {
		final List<Object> values = new ArrayList<>();
		for (final Cell cell : row) {
			final Object value = value(cell, evaluator);
			if (value != null) {
				values.addAll(Collections.nCopies(cell.getColumnIndex() - values.size(), null));
				values.add(value);
			}
		}
		return values;
	}

	private static Object value(final Cell cell, final FormulaEvaluator evaluator) {
		final CellValue value;
		try {
			value = evaluator.evaluate(cell);
		} catch (final RuntimeException e) {
			throw new IllegalArgumentException("Cannot evaluate the formula in " + location(cell) + ": " + e.getMessage(),
					e);
		}
		if (value == null) {
			return null;
		}
		return switch (value.getCellType()) {
		case STRING -> value.getStringValue();
		case BOOLEAN -> value.getBooleanValue();
		case NUMERIC -> DateUtil.isCellDateFormatted(cell)
				? DateUtil.getLocalDateTime(value.getNumberValue(), isDate1904(cell.getSheet().getWorkbook()))
				: ExcelCellValues.toNumber(value.getNumberValue());
		case ERROR -> throw new IllegalArgumentException("The cell " + location(cell) + " holds an error: "
				+ value.formatAsString());
		default -> null;
		};
	}

	private static boolean isDate1904(final Workbook workbook) {
		return workbook instanceof final org.apache.poi.ss.usermodel.Date1904Support support && support.isDate1904();
	}

	private static String location(final Cell cell) {
		return cell.getSheet().getSheetName() + "!"
				+ new CellReference(cell.getRowIndex(), cell.getColumnIndex()).formatAsString();
	}

	/**
	 * Writes sheets. Numbers and booleans become cells of that type, null an empty cell
	 * and anything else text.
	 *
	 * @throws IllegalArgumentException when Excel accepts no sheet of that name or no
	 *                                  text of that length
	 */
	public static void write(final OutputStream out, final DataFormat format,
			final Map<String, ? extends List<? extends List<?>>> sheets) throws IOException {
		try (Workbook workbook = requireWorkbook(format) == DataFormat.EXCEL2003 ? new HSSFWorkbook()
				: new XSSFWorkbook()) {
			sheets.forEach((name, rows) -> {
				// The workbook would cut a longer name without an error.
				if (name.length() > MAX_NAME_LENGTH) {
					throw new IllegalArgumentException(
							"The sheet name " + name + " is longer than " + MAX_NAME_LENGTH + " characters");
				}
				WorkbookUtil.validateSheetName(name);
				final Sheet sheet = workbook.createSheet(name);
				for (int i = 0; i < rows.size(); i++) {
					final Row row = sheet.createRow(i);
					final List<?> values = rows.get(i);
					for (int j = 0; j < values.size(); j++) {
						set(row, j, values.get(j));
					}
				}
			});
			workbook.write(out);
		}
	}

	private static void set(final Row row, final int index, final Object value) {
		switch (value) {
		case null -> {
			// An empty cell.
		}
		case final Number number -> row.createCell(index, CellType.NUMERIC).setCellValue(number.doubleValue());
		case final Boolean bool -> row.createCell(index, CellType.BOOLEAN).setCellValue(bool);
		default -> row.createCell(index, CellType.STRING).setCellValue(value.toString());
		}
	}

	private static DataFormat requireWorkbook(final DataFormat format) {
		if (format == null || !format.isWorkbook()) {
			throw new IllegalArgumentException("Workbook format is required: " + format);
		}
		return format;
	}
}
