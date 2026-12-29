/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.util.Comparator;

import dev.sqlapp.data.schemas.Table;

/**
 * Identifies a table in the diagram and in the layout file.
 *
 * @param catalog catalog name, or {@code null}
 * @param schema  schema name, or {@code null}
 * @param name    table name
 */
record TableKey(String catalog, String schema, String name) implements Comparable<TableKey> {
	private static final Comparator<String> NAMES = Comparator.nullsFirst(Comparator.naturalOrder());
	private static final Comparator<TableKey> ORDER = Comparator.comparing(TableKey::catalog, NAMES)
			.thenComparing(TableKey::schema, NAMES).thenComparing(TableKey::name, NAMES);

	static TableKey of(final Table table) {
		return new TableKey(table.getCatalogName(), table.getSchemaName(), table.getName());
	}

	@Override
	public int compareTo(final TableKey other) {
		return ORDER.compare(this, other);
	}

	@Override
	public String toString() {
		return schema == null ? name : schema + "." + name;
	}
}
