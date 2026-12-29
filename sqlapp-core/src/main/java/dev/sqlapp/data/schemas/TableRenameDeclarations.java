/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An immutable list of declared table renames, used with
 * {@link RenameDetection#EXPLICIT}. The rules are those of
 * {@link ColumnRenameDeclarations}: duplicates, chains and swaps are rejected.
 * {@link TableRenames} checks the declarations against the schemas and applies
 * them.
 */
public final class TableRenameDeclarations {

	/** No declarations. */
	public static final TableRenameDeclarations EMPTY = new TableRenameDeclarations(List.of());

	private final List<TableRenameDeclaration> declarations;

	private TableRenameDeclarations(final List<TableRenameDeclaration> declarations) {
		this.declarations = declarations;
	}

	/**
	 * @param declarations declarations in file order
	 * @return the declarations
	 * @throws RenameDeclarationException for a duplicate, a chain or a swap
	 */
	public static TableRenameDeclarations of(final List<TableRenameDeclaration> declarations) {
		final List<TableRenameDeclaration> copy = List.copyOf(declarations);
		final List<String> errors = new ArrayList<>();
		final Map<List<String>, TableRenameDeclaration> byFrom = new HashMap<>();
		final Map<List<String>, TableRenameDeclaration> byTo = new HashMap<>();
		for (final TableRenameDeclaration declaration : copy) {
			final TableRenameDeclaration sameFrom = byFrom.putIfAbsent(key(declaration, declaration.from()),
					declaration);
			if (sameFrom != null) {
				errors.add("Two renames of the same table: " + sameFrom + " and " + declaration);
			}
			final TableRenameDeclaration sameTo = byTo.putIfAbsent(key(declaration, declaration.to()), declaration);
			if (sameTo != null) {
				errors.add("Two renames to the same table: " + sameTo + " and " + declaration);
			}
		}
		for (final TableRenameDeclaration declaration : copy) {
			final TableRenameDeclaration next = byFrom.get(key(declaration, declaration.to()));
			if (next != null) {
				errors.add("Chained or swapped table names are not supported; declare the final name only, or rename "
						+ "through a temporary name in a separate change: " + declaration + " and " + next);
			}
		}
		if (!errors.isEmpty()) {
			throw new RenameDeclarationException("Invalid table rename declarations: " + String.join("; ", errors));
		}
		return copy.isEmpty() ? EMPTY : new TableRenameDeclarations(copy);
	}

	private static List<String> key(final TableRenameDeclaration declaration, final String table) {
		return Arrays.asList(declaration.catalogName(), declaration.schemaName(), table);
	}

	/**
	 * @return the declarations in file order
	 */
	public List<TableRenameDeclaration> declarations() {
		return declarations;
	}

	/**
	 * @return true when nothing is declared
	 */
	public boolean isEmpty() {
		return declarations.isEmpty();
	}

	/**
	 * @return every declaration in the other direction, for version-down SQL
	 */
	public TableRenameDeclarations reversed() {
		return isEmpty() ? this
				: new TableRenameDeclarations(declarations.stream().map(TableRenameDeclaration::reversed).toList());
	}

	/**
	 * Resolves column renames to the table names after the change. A column rename
	 * can name its table by the old or the new name; both are unambiguous, because
	 * the new name cannot exist before the change. For the same reason the result is
	 * also right for {@link #reversed()} declarations.
	 *
	 * @param columns column renames
	 * @return the column renames with the table names after the change
	 * @throws RenameDeclarationException when two column renames conflict once they
	 *                                    name the same table
	 */
	public ColumnRenameDeclarations resolve(final ColumnRenameDeclarations columns) {
		if (isEmpty() || columns.isEmpty()) {
			return columns;
		}
		final Map<List<String>, String> names = new HashMap<>();
		declarations.forEach(declaration -> names.put(key(declaration, declaration.from()), declaration.to()));
		return ColumnRenameDeclarations.of(columns.declarations().stream().map(column -> {
			final String name = names
					.get(Arrays.asList(column.catalogName(), column.schemaName(), column.tableName()));
			return name == null ? column
					: new ColumnRenameDeclaration(column.catalogName(), column.schemaName(), name, column.from(),
							column.to(), column.note());
		}).toList());
	}

	@Override
	public boolean equals(final Object obj) {
		return obj instanceof TableRenameDeclarations other && declarations.equals(other.declarations);
	}

	@Override
	public int hashCode() {
		return declarations.hashCode();
	}

	@Override
	public String toString() {
		return declarations.toString();
	}
}
