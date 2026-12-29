/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ColumnRenameDeclaration;
import dev.sqlapp.data.schemas.ColumnRenameDeclarations;
import dev.sqlapp.data.schemas.RenameDeclarationException;
import dev.sqlapp.data.schemas.RenameDeclarations;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TableRenameDeclaration;
import dev.sqlapp.data.schemas.TableRenameDeclarations;

/**
 * Knows the baseline name of every table and column. The renames are the
 * difference to the current names, so repeated and undone renames need no
 * special treatment.
 */
final class DesignerRenames {

	/**
	 * An entry of the file that is not a rename of this design.
	 *
	 * @param declaration a table or column declaration
	 * @param finished    whether the baseline already has the new name
	 */
	record Entry(Object declaration, boolean finished) {
		@Override
		public String toString() {
			return declaration + (finished ? " (finished: the baseline has the new name)"
					: " (does not fit the baseline and this Schema)");
		}
	}

	/**
	 * @param declarations what to store
	 * @param problems     renames that cannot be declared, for the user
	 * @param storable     false when an entry of the file contradicts a new rename; the
	 *                     user has to remove the entry first
	 */
	record State(RenameDeclarations declarations, List<String> problems, boolean storable) {
	}

	private record Origin(String name, String note) {
	}

	private final Map<Table, Origin> tables = new IdentityHashMap<>();
	private final Map<Column, Origin> columns = new IdentityHashMap<>();
	/** Names in the baseline. */
	private final Map<TableKey, Set<String>> baseline = new HashMap<>();
	private final List<Entry> entries = new ArrayList<>();

	/**
	 * @param design   tables as they are now
	 * @param before   tables of the baseline, or {@code null} to use the design as it
	 *                 is now, less the declared renames
	 * @param existing declarations of earlier sessions
	 */
	DesignerRenames(final Collection<Table> design, final Collection<Table> before,
			final RenameDeclarations existing) {
		final Map<TableKey, Table> current = new HashMap<>();
		design.forEach(table -> current.put(TableKey.of(table), table));
		if (before != null)
			before.forEach(table -> baseline.put(TableKey.of(table), names(table)));
		final Map<Table, TableRenameDeclaration> tableRenames = new IdentityHashMap<>();
		for (final TableRenameDeclaration declaration : existing.tables().declarations()) {
			final TableKey from = key(declaration, declaration.from());
			final TableKey to = key(declaration, declaration.to());
			if (current.containsKey(to) && !current.containsKey(from)
					&& (before == null || baseline.containsKey(from) && !baseline.containsKey(to)))
				tableRenames.put(current.get(to), declaration);
			else
				entries.add(new Entry(declaration,
						before != null && baseline.containsKey(to) && !baseline.containsKey(from)));
		}
		final Set<ColumnRenameDeclaration> open = new HashSet<>(existing.columns().declarations());
		for (final Table table : design) {
			final TableRenameDeclaration renamed = tableRenames.get(table);
			final Origin origin = renamed == null ? new Origin(table.getName(), null)
					: new Origin(renamed.from(), renamed.note());
			final TableKey key = key(table, origin.name());
			if (before != null && !baseline.containsKey(key))
				continue;
			tables.put(table, origin);
			columns(table, origin, before == null ? null : baseline.get(key), existing.columns(), open);
			if (before == null) {
				final Set<String> names = new HashSet<>();
				table.getColumns().forEach(column -> names.add(columns.get(column).name()));
				baseline.put(key, names);
			}
		}
		for (final ColumnRenameDeclaration declaration : existing.columns().declarations())
			if (open.contains(declaration))
				entries.add(new Entry(declaration, before != null && isFinished(declaration)));
	}

	private void columns(final Table table, final Origin origin, final Set<String> before,
			final ColumnRenameDeclarations existing, final Set<ColumnRenameDeclaration> open) {
		final Set<String> current = names(table);
		final Map<String, ColumnRenameDeclaration> renamed = new HashMap<>();
		for (final ColumnRenameDeclaration declaration : existing.declarations()) {
			if (key(table, declaration.tableName())
					.equals(new TableKey(declaration.catalogName(), declaration.schemaName(), declaration.tableName()))
					&& (declaration.tableName().equals(table.getName())
							|| declaration.tableName().equals(origin.name()))
					&& current.contains(declaration.to()) && !current.contains(declaration.from())
					&& (before == null || before.contains(declaration.from()) && !before.contains(declaration.to()))
					&& renamed.putIfAbsent(declaration.to(), declaration) == null)
				open.remove(declaration);
		}
		for (final Column column : table.getColumns()) {
			final ColumnRenameDeclaration declaration = renamed.get(column.getName());
			if (declaration != null)
				columns.put(column, new Origin(declaration.from(), declaration.note()));
			else if (before == null || before.contains(column.getName()))
				columns.put(column, new Origin(column.getName(), null));
		}
	}

	private boolean isFinished(final ColumnRenameDeclaration declaration) {
		final Set<String> names = baseline.get(
				new TableKey(declaration.catalogName(), declaration.schemaName(), declaration.tableName()));
		return names != null && names.contains(declaration.to()) && !names.contains(declaration.from());
	}

	private static Set<String> names(final Table table) {
		final Set<String> result = new HashSet<>();
		table.getColumns().forEach(column -> result.add(column.getName()));
		return result;
	}

	private static TableKey key(final TableRenameDeclaration declaration, final String name) {
		return new TableKey(declaration.catalogName(), declaration.schemaName(), name);
	}

	private static TableKey key(final Table table, final String name) {
		final TableKey key = TableKey.of(table);
		return new TableKey(key.catalog(), key.schema(), name);
	}

	/** @return entries of the file that are kept although they do not apply */
	List<Entry> entries() {
		return List.copyOf(entries);
	}

	void remove(final Collection<Entry> removed) {
		entries.removeAll(removed);
	}

	/** @return the renames from the baseline to the tables as they are now */
	State state(final Collection<Table> design) {
		final List<String> problems = new ArrayList<>();
		final List<TableRenameDeclaration> tableRenames = new ArrayList<>();
		final List<ColumnRenameDeclaration> columnRenames = new ArrayList<>();
		final Set<TableKey> current = new HashSet<>();
		design.forEach(table -> current.add(TableKey.of(table)));
		for (final Table table : design) {
			final Origin origin = tables.get(table);
			if (origin == null)
				continue;
			final TableKey now = TableKey.of(table);
			final TableKey was = key(table, origin.name());
			if (!origin.name().equals(table.getName())) {
				if (baseline.containsKey(now) || current.contains(was)) {
					problems.add(reused("Table", was.toString(), table.getName(),
							baseline.containsKey(now) ? table.getName() : origin.name()));
					// The table is dropped and created, so its columns are not renamed either.
					continue;
				}
				tableRenames.add(new TableRenameDeclaration(now.catalog(), now.schema(), origin.name(),
						table.getName(), origin.note()));
			}
			final Set<String> before = baseline.get(was);
			final Set<String> names = names(table);
			for (final Column column : table.getColumns()) {
				final Origin old = columns.get(column);
				if (old == null || old.name().equals(column.getName()))
					continue;
				if (before.contains(column.getName()) || names.contains(old.name()))
					problems.add(reused("Column", was + "." + old.name(), column.getName(),
							before.contains(column.getName()) ? column.getName() : old.name()));
				else
					columnRenames.add(new ColumnRenameDeclaration(now.catalog(), now.schema(), origin.name(),
							old.name(), column.getName(), old.note()));
			}
		}
		final var result = declarations(tableRenames, columnRenames, List.of());
		try {
			return new State(declarations(tableRenames, columnRenames, entries), problems, true);
		} catch (final RenameDeclarationException e) {
			problems.add("The renames are not stored until the old entries are removed with Renames: "
					+ e.getMessage());
			return new State(result, problems, false);
		}
	}

	private static RenameDeclarations declarations(final List<TableRenameDeclaration> tables,
			final List<ColumnRenameDeclaration> columns, final List<Entry> kept) {
		final List<TableRenameDeclaration> allTables = new ArrayList<>(tables);
		final List<ColumnRenameDeclaration> allColumns = new ArrayList<>(columns);
		for (final Entry entry : kept) {
			if (entry.declaration() instanceof TableRenameDeclaration table)
				allTables.add(table);
			else
				allColumns.add((ColumnRenameDeclaration) entry.declaration());
		}
		return new RenameDeclarations(TableRenameDeclarations.of(allTables), ColumnRenameDeclarations.of(allColumns));
	}

	private static String reused(final String object, final String from, final String to, final String name) {
		return object + " " + from + " to " + to + ": the name " + name
				+ " is used before and after the change, so this is a DROP and ADD. To keep the data, rename through"
				+ " a temporary name in a separate change.";
	}
}
