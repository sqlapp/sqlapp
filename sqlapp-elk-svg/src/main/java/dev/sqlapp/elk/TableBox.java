/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.elk;

import java.util.List;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * Size, position and texts of one table in a diagram, without any output format.
 *
 * @param table     the table
 * @param title     the header text for the selected name mode
 * @param rows      the shown columns
 * @param x         left edge; 0 when only measured
 * @param y         top edge; 0 when only measured
 * @param width     width
 * @param height    height
 * @param typeWidth width of the data type part of a row
 */
public record TableBox(Table table, String title, List<Row> rows, double x, double y, double width, double height,
		double typeWidth) {

	/**
	 * One shown column.
	 *
	 * @param column the column
	 * @param name   the name for the selected name mode
	 * @param type   data type text
	 */
	public record Row(Column column, String name, String type) {
	}

	public TableBox {
		rows = List.copyOf(rows);
	}
}
