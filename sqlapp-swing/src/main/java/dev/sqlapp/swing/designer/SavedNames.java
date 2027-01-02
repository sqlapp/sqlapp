/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * The names that each table and column had when the design was opened or saved.
 * SQL is made from a saved design, so a new baseline has one of these names and
 * not always the present one. Deleted objects are kept, because undo can bring
 * them back.
 */
final class SavedNames {
	private final Map<Table, List<TableKey>> tables = new IdentityHashMap<>();
	private final Map<Column, List<String>> columns = new IdentityHashMap<>();
	private final Map<Column, Table> owners = new IdentityHashMap<>();

	void record(final Collection<Table> design) {
		for (final Table table : design) {
			add(tables.computeIfAbsent(table, key -> new ArrayList<>()), TableKey.of(table));
			for (final Column column : table.getColumns()) {
				owners.put(column, table);
				add(columns.computeIfAbsent(column, key -> new ArrayList<>()), column.getName());
			}
		}
	}

	private static <N> void add(final List<N> names, final N name) {
		// The latest name is the last one.
		names.remove(name);
		names.add(name);
	}

	Set<Table> tables() {
		final Set<Table> result = SchemaEditor.identitySet();
		result.addAll(tables.keySet());
		return result;
	}

	/** @return the columns of a table, with deleted ones */
	Set<Column> columns(final Table table) {
		final Set<Column> result = SchemaEditor.identitySet();
		owners.forEach((column, owner) -> {
			if (owner == table)
				result.add(column);
		});
		return result;
	}

	List<TableKey> names(final Table table) {
		return tables.getOrDefault(table, List.of());
	}

	List<String> names(final Column column) {
		return columns.getOrDefault(column, List.of());
	}
}
