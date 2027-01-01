/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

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
	 * @param replaced    whether the baseline has an intermediate name, so that
	 *                    another declaration describes the rest of the rename
	 */
	record Entry(Object declaration, boolean finished, boolean replaced) {
		Entry(final Object declaration, final boolean finished) {
			this(declaration, finished, false);
		}

		/** @return whether the entry is not needed any more */
		boolean done() {
			return finished || replaced;
		}

		@Override
		public String toString() {
			return declaration + (finished ? " (finished: the baseline has the new name)"
					: replaced ? " (the baseline has another name now, so a new entry replaces it)"
							: " (does not fit the baseline and this Schema)");
		}
	}

	/**
	 * A table or column whose name in a new baseline is not certain.
	 *
	 * @param object a Table or a Column
	 * @param label  for the user
	 * @param names  names of the baseline that it can have
	 */
	record Question(Object object, String label, List<String> names) {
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
	/** Entries that the user removed; they stay in the file until it is saved. */
	private final Set<Object> removedDeclarations = new HashSet<>();
	/** Declarations of the file with the table or column that they renamed. */
	private final Map<Object, Object> declared = new LinkedHashMap<>();
	private final Map<Table, List<String>> openTables = new IdentityHashMap<>();
	private final Map<Column, List<String>> openColumns = new IdentityHashMap<>();
	private RenameDeclarations file;

	/**
	 * @param design   tables as they are now
	 * @param before   tables of the baseline, or {@code null} to use the design as it
	 *                 is now, less the declared renames
	 * @param existing declarations of earlier sessions
	 */
	DesignerRenames(final Collection<Table> design, final Collection<Table> before,
			final RenameDeclarations existing) {
		file = existing;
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
		Set<String> names = baseline.get(
				new TableKey(declaration.catalogName(), declaration.schemaName(), declaration.tableName()));
		if (names == null)
			// The table was renamed too, so the baseline has it under its new name.
			names = file.tables().declarations().stream()
					.filter(table -> table.from().equals(declaration.tableName())
							&& java.util.Objects.equals(table.schemaName(), declaration.schemaName())
							&& java.util.Objects.equals(table.catalogName(), declaration.catalogName()))
					.map(table -> baseline.get(key(table, table.to()))).filter(java.util.Objects::nonNull).findFirst()
					.orElse(null);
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
		removed.forEach(entry -> removedDeclarations.add(entry.declaration()));
	}

	/**
	 * Continues from a new baseline. Each table and column gets the name that it
	 * has there: one that it had in a saved design. What is not certain is left to
	 * the user, see {@link #questions()}.
	 *
	 * @param design   tables as they are now
	 * @param before   tables of the new baseline
	 * @param existing content of the rename file
	 * @param saved    names in the saved designs
	 */
	void rebase(final Collection<Table> design, final Collection<Table> before, final RenameDeclarations existing,
			final SavedNames saved) {
		file = existing;
		findDeclared(design, saved);
		baseline.clear();
		before.forEach(table -> baseline.put(TableKey.of(table), names(table)));
		openTables.clear();
		openColumns.clear();
		final Set<Table> live = SchemaEditor.identitySet();
		live.addAll(design);
		final Set<Table> all = SchemaEditor.identitySet();
		all.addAll(tables.keySet());
		all.addAll(saved.tables());
		final Map<Table, TableKey> old = new IdentityHashMap<>();
		tables.forEach((table, origin) -> old.put(table, key(table, origin.name(), saved)));
		final Map<Table, Set<TableKey>> candidates = new IdentityHashMap<>();
		for (final Table table : all) {
			final Set<TableKey> names = new LinkedHashSet<>(saved.names(table));
			if (old.containsKey(table))
				names.add(old.get(table));
			candidates.put(table, names);
		}
		final Map<Table, TableKey> found = assign(candidates, design, live, baseline.keySet(), TableKey::of);
		final Set<TableKey> free = new HashSet<>(baseline.keySet());
		free.removeAll(found.values());
		for (final Table table : all) {
			final TableKey name = found.get(table);
			if (name != null) {
				move(tables, table, name.name());
				continue;
			}
			final Origin origin = tables.remove(table);
			final List<String> choices = choices(candidates.get(table), old.containsKey(table), free).stream()
					.filter(key -> key.equals(key(table, key.name(), saved))).map(TableKey::name).sorted().toList();
			if (live.contains(table) && !choices.isEmpty()) {
				openTables.put(table, choices);
				if (origin != null)
					tables.put(table, origin);
			}
		}
		for (final Table table : all)
			if (!openTables.containsKey(table))
				rebaseColumns(table, saved);
		findEntries();
	}

	private void rebaseColumns(final Table table, final SavedNames saved) {
		final Set<Column> live = SchemaEditor.identitySet();
		live.addAll(table.getColumns());
		final Set<Column> all = saved.columns(table);
		all.addAll(live);
		final Origin origin = tables.get(table);
		final Set<String> names = origin == null ? null : baseline.get(key(table, origin.name(), saved));
		if (names == null) {
			all.forEach(columns::remove);
			return;
		}
		final Map<Column, Set<String>> candidates = new IdentityHashMap<>();
		for (final Column column : all) {
			final Set<String> used = new LinkedHashSet<>(saved.names(column));
			if (columns.containsKey(column))
				used.add(columns.get(column).name());
			candidates.put(column, used);
		}
		final Map<Column, String> found = assign(candidates, table.getColumns(), live, names, Column::getName);
		final Set<String> free = new HashSet<>(names);
		free.removeAll(found.values());
		for (final Column column : all) {
			final String name = found.get(column);
			if (name != null) {
				move(columns, column, name);
				continue;
			}
			final Origin old = columns.remove(column);
			final List<String> choices = choices(candidates.get(column), old != null, free).stream().sorted().toList();
			if (live.contains(column) && !choices.isEmpty()) {
				openColumns.put(column, choices);
				if (old != null)
					columns.put(column, old);
			}
		}
	}

	/** A name that was used before is a better choice than any other free name. */
	private static <N> Set<N> choices(final Set<N> used, final boolean known, final Set<N> free) {
		final Set<N> result = new HashSet<>(used);
		result.retainAll(free);
		return result.isEmpty() && known ? free : result;
	}

	private static <T> void move(final Map<T, Origin> origins, final T object, final String name) {
		final Origin old = origins.get(object);
		if (old == null || !old.name().equals(name))
			origins.put(object, new Origin(name, null));
	}

	/**
	 * Finds the objects that can only have one of the names. A name belongs to one
	 * object, so a certain name is no choice for the others.
	 *
	 * @param candidates the names that an object had
	 * @param live       objects that are in the design; deleted ones come second
	 */
	private static <T, N> Map<T, N> assign(final Map<T, Set<N>> candidates, final Iterable<T> design,
			final Set<T> live, final Set<N> names, final Function<T, N> current) {
		candidates.values().forEach(used -> used.retainAll(names));
		final Map<T, N> result = new IdentityHashMap<>();
		final Set<N> taken = new HashSet<>();
		for (final boolean deleted : new boolean[] { false, true }) {
			boolean changed = true;
			while (changed) {
				changed = false;
				final Map<N, List<T>> certain = new HashMap<>();
				candidates.forEach((object, used) -> {
					if (live.contains(object) != deleted && !result.containsKey(object)) {
						used.removeAll(taken);
						if (used.size() == 1)
							certain.computeIfAbsent(used.iterator().next(), name -> new ArrayList<>()).add(object);
					}
				});
				for (final var entry : certain.entrySet())
					if (entry.getValue().size() == 1) {
						result.put(entry.getValue().getFirst(), entry.getKey());
						taken.add(entry.getKey());
						changed = true;
					}
			}
		}
		// Not saved yet, but the baseline has an object of this name, as when a file is opened.
		for (final T object : design)
			if (!result.containsKey(object) && candidates.get(object).isEmpty() && names.contains(current.apply(object))
					&& taken.add(current.apply(object)))
				result.put(object, current.apply(object));
		return result;
	}

	/** Notes which object each declaration of the file is about. */
	private void findDeclared(final Collection<Table> design, final SavedNames saved) {
		declared.keySet().retainAll(java.util.stream.Stream
				.concat(file.tables().declarations().stream(), file.columns().declarations().stream())
				.collect(java.util.stream.Collectors.toSet()));
		for (final Table table : design) {
			final Origin origin = tables.get(table);
			if (origin == null)
				continue;
			final TableKey was = key(table, origin.name(), saved);
			for (final TableRenameDeclaration declaration : file.tables().declarations())
				if (key(declaration, declaration.from()).equals(was))
					declared.putIfAbsent(declaration, table);
			for (final ColumnRenameDeclaration declaration : file.columns().declarations()) {
				final TableKey key = tableKey(declaration);
				if (key.equals(was) || key.equals(TableKey.of(table)) || saved.names(table).contains(key))
					for (final Column column : table.getColumns())
						if (columns.containsKey(column) && columns.get(column).name().equals(declaration.from()))
							declared.putIfAbsent(declaration, column);
			}
		}
	}

	/** Lists the declarations of the file that the present names do not replace. */
	private void findEntries() {
		entries.clear();
		for (final TableRenameDeclaration declaration : file.tables().declarations()) {
			final Table table = (Table) declared.get(declaration);
			final Origin origin = table == null ? null : tables.get(table);
			if (origin != null && !openTables.containsKey(table) && origin.name().equals(declaration.from()))
				continue;
			final boolean open = table != null && openTables.containsKey(table);
			final boolean finished = !open && baseline.containsKey(key(declaration, declaration.to()))
					&& !baseline.containsKey(key(declaration, declaration.from()));
			entry(declaration, finished, !open && origin != null);
		}
		for (final ColumnRenameDeclaration declaration : file.columns().declarations()) {
			final Column column = (Column) declared.get(declaration);
			final Table table = column == null ? null : column.getTable();
			final Origin origin = column == null ? null : columns.get(column);
			final Origin owner = table == null ? null : tables.get(table);
			final boolean open = column != null && openColumns.containsKey(column)
					|| table != null && openTables.containsKey(table);
			if (!open && origin != null && owner != null && origin.name().equals(declaration.from())
					&& (owner.name().equals(declaration.tableName())
							|| table.getName().equals(declaration.tableName())))
				continue;
			entry(declaration, !open && isFinished(declaration), !open && origin != null && owner != null);
		}
	}

	private void entry(final Object declaration, final boolean finished, final boolean replaced) {
		if (!removedDeclarations.contains(declaration))
			entries.add(new Entry(declaration, finished, replaced && !finished));
	}

	/** @return what the user has to decide before renames can be stored */
	List<Question> questions() {
		final List<Question> result = new ArrayList<>();
		openTables.forEach((table, names) -> result.add(new Question(table, "Table " + TableKey.of(table), names)));
		openColumns.forEach((column, names) -> result
				.add(new Question(column, "Column " + column.getTable().getName() + "." + column.getName(), names)));
		result.sort(java.util.Comparator.comparing(Question::label));
		return result;
	}

	/** @param name the name in the baseline, or {@code null} for a new object */
	void answer(final Question question, final String name, final SavedNames saved) {
		if (question.object() instanceof Table table) {
			openTables.remove(table);
			if (name == null)
				tables.remove(table);
			else
				move(tables, table, name);
			rebaseColumns(table, saved);
		} else {
			final Column column = (Column) question.object();
			openColumns.remove(column);
			if (name == null)
				columns.remove(column);
			else
				move(columns, column, name);
		}
		findEntries();
	}

	private static TableKey tableKey(final ColumnRenameDeclaration declaration) {
		return new TableKey(declaration.catalogName(), declaration.schemaName(), declaration.tableName());
	}

	/** A deleted table has no Schema any more, so its place comes from a saved name. */
	private static TableKey key(final Table table, final String name, final SavedNames saved) {
		final TableKey place = saved.names(table).isEmpty() ? TableKey.of(table) : saved.names(table).getLast();
		return new TableKey(place.catalog(), place.schema(), name);
	}

	/** @return the renames from the baseline to the tables as they are now */
	State state(final Collection<Table> design) {
		final List<String> problems = new ArrayList<>();
		final List<TableRenameDeclaration> tableRenames = new ArrayList<>();
		final List<ColumnRenameDeclaration> columnRenames = new ArrayList<>();
		final Set<TableKey> current = new HashSet<>();
		design.forEach(table -> current.add(TableKey.of(table)));
		for (final Table table : design) {
			if (openTables.containsKey(table)) {
				problems.add(undecided("Table", TableKey.of(table).toString()));
				continue;
			}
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
				if (openColumns.containsKey(column)) {
					problems.add(undecided("Column", now + "." + column.getName()));
					continue;
				}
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
			final boolean undecided = design.stream().anyMatch(table -> openTables.containsKey(table)
					|| table.getColumns().stream().anyMatch(openColumns::containsKey));
			return new State(declarations(tableRenames, columnRenames, entries), problems, !undecided);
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

	private static String undecided(final String object, final String name) {
		return object + " " + name + ": its name in the new baseline is not certain. Use Renames to choose it; no"
				+ " renames are stored until then.";
	}

	private static String reused(final String object, final String from, final String to, final String name) {
		return object + " " + from + " to " + to + ": the name " + name
				+ " is used before and after the change, so this is a DROP and ADD. To keep the data, rename through"
				+ " a temporary name in a separate change.";
	}
}
