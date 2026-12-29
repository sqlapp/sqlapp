/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.Objects;

/**
 * One declared table rename within a schema. Every name is compared exactly,
 * letter case included. A {@code null} catalog or schema name means "not set";
 * it is not a wildcard.
 *
 * @param catalogName catalog of the table, or {@code null}
 * @param schemaName  schema of the table, or {@code null}
 * @param from        table name before the change
 * @param to          table name after the change
 * @param note        why the table is renamed, or {@code null}
 */
public record TableRenameDeclaration(String catalogName, String schemaName, String from, String to, String note) {

	public TableRenameDeclaration {
		from = required(from, "from");
		to = required(to, "to");
		if (from.equals(to)) {
			throw new RenameDeclarationException("A table rename needs two different names: " + from);
		}
	}

	/**
	 * @return the same rename in the other direction, used for version-down SQL
	 */
	public TableRenameDeclaration reversed() {
		return new TableRenameDeclaration(catalogName, schemaName, to, from, note);
	}

	boolean isIn(final Table table) {
		return Objects.equals(catalogName, table.getCatalogName()) && Objects.equals(schemaName, table.getSchemaName());
	}

	@Override
	public String toString() {
		return (catalogName == null ? "" : catalogName + ".") + (schemaName == null ? "" : schemaName + ".") + from
				+ " -> " + to;
	}

	private static String required(final String value, final String name) {
		if (value == null || value.isEmpty()) {
			throw new RenameDeclarationException(name + " is required in a table rename declaration");
		}
		return value;
	}
}
