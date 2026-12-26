/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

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
 * Reads cell values for the workbook row iterators. Package-private so that
 * Apache POI types stay out of the public API; sqlapp-command has its own
 * helpers for writing workbooks.
 */
final class ExcelCellValues {

	private ExcelCellValues() {
	}

	static Object getCellValue(final Cell cell) {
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
