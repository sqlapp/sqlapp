/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;

class PrimaryKeyReplacementTest {

	@Test
	void aKeyWithTheSameNameReplacesTheOldKey() {
		final Table table = new Table("T");
		final Column a = new Column("A").setDataType(DataType.INT);
		final Column b = new Column("B").setDataType(DataType.INT);
		table.getColumns().addAll(List.of(a, b));
		table.setPrimaryKey("PK", a);
		table.setPrimaryKey("PK", a, b);
		assertEquals(1, table.getConstraints().size());
		assertEquals(List.of("A", "B"), table.getConstraints().getPrimaryKeyConstraint().getColumns().stream()
				.map(ReferenceColumn::getName).toList());
	}
}
