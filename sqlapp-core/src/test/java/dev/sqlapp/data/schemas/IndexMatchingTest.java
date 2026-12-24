/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class IndexMatchingTest {

	private static Index index(final String name, final String where, final String... includes) {
		final Index index = new Index(name);
		index.setTableName("emp");
		index.getColumns().add("dept_id");
		index.getIncludedColumns().add(includes);
		index.setWhere(where);
		return index;
	}

	private static Table table(final Index... indexes) {
		final Table table = new Table("emp");
		table.getColumns().add(new Column("dept_id"));
		for (final Index index : indexes) {
			table.getIndexes().add(index);
		}
		return table;
	}

	@Test
	void sameKeysWithAnotherPredicateOrPayloadAreDistinct() {
		final Table table = new Table("emp");
		table.getIndexes()
				.addAll(List.of(index("ix_all", null), index("ix_active", "deleted_at IS NULL"), index("ix_cover", null,
						"name")));
		assertEquals(List.of("ix_all", "ix_active", "ix_cover"),
				table.getIndexes().stream().map(Index::getName).toList(), "None hides another");
	}

	@Test
	void aMatchingNameWinsOverAnEarlierSameKeyIndex() {
		final Table table = table(index("ix_all", null), index("ix_active", "deleted_at IS NULL"));
		final Index changed = index("ix_active", "deleted_at IS NULL AND active");
		assertSame(table.getIndexes().get("ix_active"), table.getIndexes().find(changed));
	}

	@Test
	void structuralFallbackNeedsOneIndexOfTheSameStructure() {
		final Table table = table(index("ix_a", "x > 0", "name", "email"));
		// A renamed index: same keys, predicate and payload, in another order.
		assertSame(table.getIndexes().get("ix_a"), table.getIndexes().find(index("ix_b", "x > 0", "email", "name")));
		assertNull(table.getIndexes().find(index("ix_b", "x > 1", "email", "name")), "Another predicate");
		assertNull(table.getIndexes().find(index("ix_b", "x > 0", "name")), "Another payload");
		final Index unique = index("ix_b", "x > 0", "email", "name");
		unique.setUnique(true);
		assertNull(table.getIndexes().find(unique), "Another uniqueness");

		final Table twice = new Table("emp");
		twice.getIndexes().add(index("ix_a", null));
		twice.getIndexes().add(index("ix_b", null));
		assertEquals(2, twice.getIndexes().size());
		assertNull(twice.getIndexes().find(index("ix_c", null)), "Ambiguous: chosen by no collection order");
	}

	@Test
	void includedColumnsCompareAsASet() {
		final Index before = index("ix", null, "name", "email");
		final Index after = index("ix", null, "email", "name");
		assertTrue(before.equals(after), "Order of included columns means nothing");
		assertEquals(List.of("name", "email"), before.getIncludedColumns().stream().map(ReferenceColumn::getName).toList(),
				"Comparison does not reorder the index");
		assertFalse(before.equals(index("ix", null, "email")));
		assertFalse(before.equals(index("ix", null, "email", "name", "phone")));

		final Table original = table(index("ix", null, "name", "email"));
		final Table target = table(index("ix", null, "email", "name"));
		assertEquals(State.Unchanged, original.diff(target).getState());
		assertEquals(State.Modified, original.diff(table(index("ix", null, "email"))).getState());
		assertEquals(State.Modified, original.diff(table(index("ix", "x > 0", "name", "email"))).getState());
	}

	@Test
	void renamingAColumnRenamesItsIncludedReferences() {
		final Table table = table(index("ix", null, "name"));
		table.getColumns().add(new Column("name"));
		table.getColumns().get("name").setName("full_name");
		assertEquals(List.of("full_name"),
				table.getIndexes().get("ix").getIncludedColumns().stream().map(ReferenceColumn::getName).toList());
		assertEquals(List.of("dept_id"),
				table.getIndexes().get("ix").getColumns().stream().map(ReferenceColumn::getName).toList());
	}
}
