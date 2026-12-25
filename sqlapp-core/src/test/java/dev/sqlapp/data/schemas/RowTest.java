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

package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.text.ParseException;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.util.DateUtils;

public class RowTest {
	@Test
	void getAllByColumnNamesPreservesNullValuesButRejectsMissingColumns() {
		final Table table = new Table("T");
		table.getColumns().add(new Column("A").setDataType(DataType.INT));
		table.getColumns().add(new Column("B").setDataType(DataType.INT));
		final Row row = table.newRow();
		row.put("A", 10);
		row.put("B", null);
		assertEquals(Arrays.asList(10, null, 10), row.getAll("A", "B", "A"));
		final IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
				() -> row.getAll("A", "MISSING"));
		assertTrue(failure.getMessage().contains("MISSING"));
	}

	/**
	 * Supplierテスト
	 * 
	 * @throws ParseException
	 */
	@Test
	public void testSupplier() throws ParseException {
		Table table = new Table();
		table.getColumns().add(c -> {
			c.setName("COLA");
			c.setDataType(DataType.UUID);
		});
		Row row = table.newRow();
		row.putLazy(table.getColumns().get("COLA"), getUUID());
		UUID uuid1 = row.get(table.getColumns().get("COLA"));
		UUID uuid2 = row.get(table.getColumns().get("COLA"));
		assertNotNull(uuid1);
		assertNotNull(uuid2);
		assertNotEquals(uuid1, uuid2);
	}

	/**
	 * Supplierテスト
	 * 
	 * @throws ParseException
	 */
	@Test
	public void testSupplier2() throws ParseException {
		Table table = new Table();
		table.getColumns().add(c -> {
			c.setName("COLA");
			c.setDataType(DataType.INT);
		});
		Row row = table.newRow();
		row.putLazy(table.getColumns().get("COLA"), get(10L));
		Integer val = row.get(table.getColumns().get("COLA"));
		assertEquals(10, val);
	}

	private Supplier<UUID> getUUID() {
		return () -> UUID.randomUUID();
	}

	private Supplier<Long> get(long size) {
		return () -> size;
	}

	/**
	 * 値比較テスト
	 * 
	 * @throws ParseException
	 */
	@Test
	public void testCompare1() throws ParseException {
		Table table1 = getTable("table1");
		Table table2 = getTable("table2");
		Row row1 = addRow(table1, "" + 1, 2, DateUtils.parse("2013-08-30"));
		Row row2 = addRow(table2, "" + 2, 1, DateUtils.parse("2013-09-30"));
		table1.getConstraints().addPrimaryKeyConstraint("pk", table1.getColumns().get(0));
		assertTrue(row1.compareTo(row2) < 0);
		assertTrue(row2.compareTo(row1) > 0);
		//
		row1 = addRow(table1, "" + 2, 2, DateUtils.parse("2013-08-30"));
		row2 = addRow(table2, "" + 1, 1, DateUtils.parse("2013-09-30"));
		assertTrue(row1.compareTo(row2) > 0);
		assertTrue(row2.compareTo(row1) < 0);
		//
		row1 = addRow(table1, "" + 1, 2, DateUtils.parse("2013-08-30"));
		row2 = addRow(table2, "" + 1, 1, DateUtils.parse("2013-09-30"));
		assertTrue(row1.compareTo(row2) == 0);
		assertTrue(row2.compareTo(row1) == 0);
	}

	/**
	 * 値比較テスト
	 * 
	 * @throws ParseException
	 */
	@Test
	public void testCompare2() throws ParseException {
		Table table1 = getTable("table1");
		Table table2 = getTable("table2");
		Row row1 = addRow(table1, "" + 1, 2, DateUtils.parse("2013-08-30"));
		Row row2 = addRow(table2, "" + 2, 1, DateUtils.parse("2013-09-30"));
		table1.getConstraints().addPrimaryKeyConstraint("pk", table1.getColumns().get(1));
		assertTrue(row1.compareTo(row2) > 0);
		assertTrue(row2.compareTo(row1) < 0);
		//
		row1 = addRow(table1, "" + 2, 1, DateUtils.parse("2013-08-30"));
		row2 = addRow(table2, "" + 1, 2, DateUtils.parse("2013-09-30"));
		assertTrue(row1.compareTo(row2) < 0);
		assertTrue(row2.compareTo(row1) > 0);
		//
		row1 = addRow(table1, "" + 2, 10, DateUtils.parse("2013-08-30"));
		row2 = addRow(table2, "" + 1, 10, DateUtils.parse("2013-09-30"));
		assertTrue(row1.compareTo(row2) == 0);
		assertTrue(row2.compareTo(row1) == 0);
	}

	/**
	 * 値比較テスト
	 * 
	 * @throws ParseException
	 */
	@Test
	public void testCompare3() throws ParseException {
		Table table1 = getTable("table1");
		Table table2 = getTable("table2");
		Row row1 = addRow(table1, "" + 1, 2, DateUtils.parse("2013-08-30"));
		Row row2 = addRow(table2, "" + 2, 1, DateUtils.parse("2013-09-30"));
		table1.getConstraints().addPrimaryKeyConstraint("pk", table1.getColumns().get(2));
		assertTrue(row1.compareTo(row2) < 0);
		assertTrue(row2.compareTo(row1) > 0);
		//
		row1 = addRow(table1, "" + 1, 2, DateUtils.parse("2013-09-30"));
		row2 = addRow(table2, "" + 2, 1, DateUtils.parse("2013-08-30"));
		assertTrue(row1.compareTo(row2) > 0);
		assertTrue(row2.compareTo(row1) < 0);
		//
		row1 = addRow(table1, "" + 1, 2, DateUtils.parse("2013-09-30"));
		row2 = addRow(table2, "" + 2, 1, DateUtils.parse("2013-09-30"));
		assertTrue(row1.compareTo(row2) == 0);
		assertTrue(row2.compareTo(row1) == 0);
	}

	/**
	 * 値比較テスト
	 * 
	 * @throws ParseException
	 */
	@Test
	public void testCompare4() throws ParseException {
		Table table1 = getTable("table1");
		Table table2 = getTable("table2");
		Row row1 = addRow(table1, "" + 2, 1, DateUtils.parse("2013-08-30"));
		Row row2 = addRow(table2, "" + 2, 1, DateUtils.parse("2013-09-30"));
		table1.getConstraints().addPrimaryKeyConstraint("pk", table1.getColumns().get(0), table1.getColumns().get(1));
		assertTrue(row1.compareTo(row2) == 0);
		assertTrue(row2.compareTo(row1) == 0);
		//
		row1 = addRow(table1, "" + 1, 2, DateUtils.parse("2013-09-30"));
		row2 = addRow(table2, "" + 1, 2, DateUtils.parse("2013-08-30"));
		assertTrue(row1.compareTo(row2) == 0);
		assertTrue(row2.compareTo(row1) == 0);
		//
		row1 = addRow(table1, "" + 1, 1, DateUtils.parse("2013-09-30"));
		row2 = addRow(table2, "" + 1, 2, DateUtils.parse("2013-09-30"));
		assertTrue(row1.compareTo(row2) < 0);
		assertTrue(row2.compareTo(row1) > 0);
		//
		row1 = addRow(table1, "" + 2, 2, DateUtils.parse("2013-09-30"));
		row2 = addRow(table2, "" + 1, 2, DateUtils.parse("2013-09-30"));
		assertTrue(row1.compareTo(row2) > 0);
		assertTrue(row2.compareTo(row1) < 0);
	}

	/**
	 * 値比較テスト
	 * 
	 * @throws ParseException
	 */
	@Test
	public void testCompare5() throws ParseException {
		Table table1 = getTable("table1");
		Table table2 = getTable("table2");
		Row row1 = addRow(table1, "" + 2, 1, DateUtils.parse("2013-08-30"));
		Row row2 = addRow(table2, "" + 2, 1, DateUtils.parse("2013-08-30"));
		table1.getConstraints().addPrimaryKeyConstraint("pk", table1.getColumns().get(0), table1.getColumns().get(1),
				table1.getColumns().get(2));
		assertTrue(row1.compareTo(row2) == 0);
		assertTrue(row2.compareTo(row1) == 0);
		//
		row1 = addRow(table1, "" + 1, 2, DateUtils.parse("2013-09-30"));
		row2 = addRow(table2, "" + 1, 2, DateUtils.parse("2013-08-30"));
		assertTrue(row1.compareTo(row2) > 0);
		assertTrue(row2.compareTo(row1) < 0);
		//
		row1 = addRow(table1, "" + 1, 1, DateUtils.parse("2013-09-30"));
		row2 = addRow(table2, "" + 1, 2, DateUtils.parse("2013-09-30"));
		assertTrue(row1.compareTo(row2) < 0);
		assertTrue(row2.compareTo(row1) > 0);
		//
		row1 = addRow(table1, "" + 2, 2, DateUtils.parse("2013-09-30"));
		row2 = addRow(table2, "" + 1, 2, DateUtils.parse("2013-09-30"));
		assertTrue(row1.compareTo(row2) > 0);
		assertTrue(row2.compareTo(row1) < 0);
	}

	private Row addRow(Table table, Object... args) {
		Row row = table.newRow();
		int i = 0;
		for (Object arg : args) {
			row.put(i++, arg);
		}
		table.getRows().add(row);
		return row;
	}

	private Table getTable(String name) {
		Table table = new Table(name);
		Column column = table.newColumn().setName("col1");
		column.setDataType(DataType.VARCHAR).setLength(255);
		table.getColumns().add(column);
		//
		column = table.newColumn().setName("col2");
		column.setDataType(DataType.INT);
		table.getColumns().add(column);
		//
		column = table.newColumn().setName("col3");
		column.setDataType(DataType.DATETIME);
		table.getColumns().add(column);
		return table;
	}

	private static Table remarksTable() {
		Table table = new Table("t");
		table.getColumns().add(new Column("a").setDataType(DataType.VARCHAR));
		table.getColumns().add(new Column("b").setDataType(DataType.VARCHAR));
		return table;
	}

	private static Object field(Row row, String name) throws ReflectiveOperationException {
		java.lang.reflect.Field field = Row.class.getDeclaredField(name);
		field.setAccessible(true);
		return field.get(row);
	}

	@Test
	public void putAllocatesRemarksAndOptionsOnlyWhenWritten() throws ReflectiveOperationException {
		Table table = remarksTable();
		Row row = table.newRow();
		row.put(table.getColumns().get("a"), "x");
		row.put(table.getColumns().get("b"), "y");
		assertNull(row.getRemarks(table.getColumns().get("a")));
		assertNull(row.getOption(table.getColumns().get("b")));
		assertNull(field(row, "remarks"));
		assertNull(field(row, "options"));
		row.putRemarks(table.getColumns().get("b"), "note");
		row.putOption(table.getColumns().get("a"), "opt");
		assertEquals("note", row.getRemarks(table.getColumns().get("b")));
		assertNull(row.getRemarks(table.getColumns().get("a")));
		assertEquals("opt", row.getOption(table.getColumns().get("a")));
		assertNull(row.getOption(table.getColumns().get("b")));
	}

	@Test
	public void remarksGrowWithAddedColumns() {
		Table table = remarksTable();
		Row row = table.newRow();
		row.putRemarks(table.getColumns().get("a"), "note");
		table.getColumns().add(new Column("c").setDataType(DataType.VARCHAR));
		row.put(table.getColumns().get("c"), "z");
		row.putRemarks(table.getColumns().get("c"), "late");
		assertEquals("note", row.getRemarks(table.getColumns().get("a")));
		assertEquals("late", row.getRemarks(table.getColumns().get("c")));
	}

	@Test
	public void missingRemarksEqualRemarksThatAreAllNull() {
		Table table = remarksTable();
		Row plain = table.newRow();
		plain.put(table.getColumns().get("a"), "x");
		Row cleared = table.newRow();
		cleared.put(table.getColumns().get("a"), "x");
		cleared.putRemarks(table.getColumns().get("a"), null);
		cleared.putOption(table.getColumns().get("b"), null);
		assertTrue(plain.equals(cleared));
		assertTrue(cleared.equals(plain));
		Row noted = table.newRow();
		noted.put(table.getColumns().get("a"), "x");
		noted.putRemarks(table.getColumns().get("a"), "note");
		assertNotEquals(plain, noted);
	}
}
