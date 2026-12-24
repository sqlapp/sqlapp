/* Copyright (C) 2007-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.rowiterator;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellValue;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Workbook;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectUtils;
import dev.sqlapp.data.schemas.Column;

/**
 * Reads Excel cell values for the readers in this package and for sqlapp
 * modules that read workbooks (sqlapp-command). It is the only public sqlapp-core
 * class with Apache POI types in its signatures. POI is an {@code implementation}
 * dependency of sqlapp-core, so a caller must declare POI itself.
 */
public final class ExcelCells {

	private ExcelCells() {
	}

	/**
	 * Returns the value of a cell. A formula is evaluated; a date-formatted number
	 * is a {@link java.util.Date}; a whole number is an {@link Integer} or a
	 * {@link Long}, any other number a {@link Double}.
	 *
	 * @param cell the cell, or null
	 * @return the value, or null for a missing or blank cell
	 */
	public static Object getCellValue(final Cell cell) {
		if (cell == null) {
			return null;
		}
		switch (cell.getCellType()) {
		case BLANK:
			return null;
		case _NONE:
			return null;
		case BOOLEAN:
			return cell.getBooleanCellValue();
		case NUMERIC:
			if (DateUtil.isCellDateFormatted(cell)) {
				return cell.getDateCellValue();
			} else {
				return toNumber(cell.getNumericCellValue());
			}
		case STRING:
			return cell.getStringCellValue();
		case FORMULA:
			return getFormulaCellValue(cell);
		default:
			;
		}
		return null;
	}

	private static Object toNumber(double n) {
		int i = (int) n;
		if (n == (double) i) {
			return i;
		}
		long l = (long) n;
		if (n == (double) l) {
			return l;
		}
		return n;
	}

	private static Object getFormulaCellValue(final Cell cell) {
		final CellValue value = getEvaluatedCellValue(cell);
		switch (value.getCellType()) {
		case BLANK:
			return null;
		case _NONE:
			return null;
		case BOOLEAN:
			return value.getBooleanValue();
		case NUMERIC:
			if (DateUtil.isCellDateFormatted(cell)) {
				return DateUtil.getJavaDate(value.getNumberValue());
			} else {
				return toNumber(value.getNumberValue());
			}
		case STRING:
			return value.getStringValue();
		default:
			;
		}
		return null;
	}

	private static CellValue getEvaluatedCellValue(final Cell cell) {
		final Workbook book = cell.getSheet().getWorkbook();
		final CreationHelper helper = book.getCreationHelper();
		final FormulaEvaluator evaluator = helper.createFormulaEvaluator();
		final CellValue value = evaluator.evaluate(cell);
		return value;
	}

	static void setColumnType(final Cell cell, final Column column) {
		switch (cell.getCellType()) {
		case BLANK:
			if (column.getDataType() != null && column.getDataType() != DataType.NVARCHAR) {
				return;
			}
			column.setDataType(DataType.NVARCHAR);
			column.setLength(DialectUtils.getDefaultTypeLength(null));
			break;
		case BOOLEAN:
			if (column.getDataType() != null && column.getDataType() != DataType.BOOLEAN) {
				return;
			}
			column.setDataType(DataType.BOOLEAN);
			break;
		case NUMERIC:
			if (DateUtil.isCellDateFormatted(cell)) {
				if (column.getDataType() != null && column.getDataType() != DataType.DATETIME) {
					return;
				}
				column.setDataType(DataType.DATETIME);
			} else {
				if (hasDecimalPoint(cell)) {
					column.setDataType(DataType.DOUBLE);
				} else {
					if (column.getDataType() != DataType.DOUBLE) {
						column.setDataType(DataType.BIGINT);
					}
				}
			}
			break;
		case STRING:
			column.setDataType(DataType.NVARCHAR);
			column.setLength(DialectUtils.getDefaultTypeLength(null));
		default:
			;
		}
	}

	private static boolean hasDecimalPoint(final Cell cell) {
		final double dbValue = cell.getNumericCellValue();
		final double dbValue2 = Math.round(dbValue);
		return dbValue != dbValue2;
	}
}
