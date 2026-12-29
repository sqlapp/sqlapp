/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;

/** A column inserted before others must not give them the values of others. */
class ColumnInsertRowTest {

	private static Column column(final String name) {
		return new Column(name).setDataType(DataType.VARCHAR).setLength(10);
	}

	private static Table table() {
		final Table table = new Table("T");
		for (final String name : List.of("A", "B", "C"))
			table.getColumns().add(column(name));
		for (int i = 0; i < 2; i++) {
			final Row row = table.newRow();
			for (final Column column : table.getColumns())
				row.put(column, column.getName().toLowerCase() + i);
			row.putRemarks(table.getColumns().get("C"), "note" + i);
			table.getRows().add(row);
		}
		return table;
	}

	private static void assertValues(final Table table, final String... inserted) {
		for (int i = 0; i < 2; i++) {
			final Row row = table.getRows().get(i);
			for (final String name : List.of("A", "B", "C"))
				assertEquals(name.toLowerCase() + i, row.get(name));
			assertEquals("note" + i, row.getRemarks("C"));
			for (final String name : inserted)
				assertNull(row.get(name));
		}
	}

	@Test
	void valuesFollowTheirColumns() {
		for (int index = 0; index <= 3; index++) {
			final Table table = table();
			table.getColumns().add(index, column("X"));
			assertEquals("X", table.getColumns().get(index).getName());
			assertValues(table, "X");
		}
	}

	@Test
	void valuesFollowTheirColumnsForSeveralColumns() {
		final Table table = table();
		table.getColumns().addAll(1, List.of(column("X"), column("Y")));
		assertValues(table, "X", "Y");
		table.getColumns().remove("X");
		assertValues(table, "Y");
	}
}
