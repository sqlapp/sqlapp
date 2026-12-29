/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Applies declared table renames before a schema diff. The diff matches tables
 * by name, so a renamed table would be a DROP and a CREATE. This step renames
 * the tables in a copy of the schema before the change; the model updates
 * foreign keys and other named references in the copy. Comparing the copy with
 * the schema after the change then finds only the remaining differences.
 *
 * <pre>
 * TableRenames renames = TableRenames.apply(before, after, equalsHandler);
 * // 1. rename SQL for renames.renamed()
 * // 2. diff of renames.before() with after, using renames.equalsHandler()
 * </pre>
 *
 * @param before        the schema before the change with the new table names: a
 *                      copy, or the input itself when nothing is renamed
 * @param equalsHandler handler for the remaining diff, without table renames and
 *                      with column renames resolved to the new table names
 * @param renamed       the renamed tables in declaration order
 * @param warnings      declarations that do not apply, and synonyms that keep
 *                      the old name
 */
public record TableRenames(DbCommonObject<?> before, EqualsHandler equalsHandler, List<Renamed> renamed,
		List<Warning> warnings) {

	/** Warning code: a synonym still names the table by its old name. */
	public static final String RENAME_SYNONYM = "RENAME_SYNONYM";

	/**
	 * One table that is renamed.
	 *
	 * @param declaration the declaration
	 * @param original    the table in the input, with its old name
	 * @param table       the table in the copy, with its new name
	 */
	public record Renamed(TableRenameDeclaration declaration, Table original, Table table) {
	}

	/**
	 * A declaration to look at that is not an error.
	 *
	 * @param code        {@link ColumnRenameDeclarations#RENAME_ALREADY_APPLIED},
	 *                    {@link ColumnRenameDeclarations#RENAME_UNUSED} or
	 *                    {@link #RENAME_SYNONYM}
	 * @param declaration the declaration
	 * @param message     what to check
	 */
	public record Warning(String code, TableRenameDeclaration declaration, String message) {
	}

	public TableRenames {
		renamed = List.copyOf(renamed);
		warnings = List.copyOf(warnings);
	}

	/**
	 * Checks the table rename declarations of the handler and applies them to a copy
	 * of {@code before}. The inputs are not changed.
	 *
	 * @param before        schema before the change: a Catalog, a Schema, a Table or
	 *                      a collection of them
	 * @param after         schema after the change, of the same kind
	 * @param equalsHandler handler with the declarations
	 * @return the renamed copy and the handler for the remaining diff
	 * @throws RenameDeclarationException when a declaration contradicts the schemas
	 */
	public static TableRenames apply(final DbCommonObject<?> before, final DbCommonObject<?> after,
			final EqualsHandler equalsHandler) {
		equalsHandler.validateRenameSettings();
		final TableRenameDeclarations declarations = equalsHandler.getTableRenameDeclarations();
		if (declarations.isEmpty()) {
			return new TableRenames(before, equalsHandler, List.of(), List.of());
		}
		final List<Table> beforeTables = ColumnRenameDeclarations.tables(before);
		final List<Table> afterTables = ColumnRenameDeclarations.tables(after);
		final List<TableRenameDeclaration> applied = new ArrayList<>();
		final List<Warning> warnings = new ArrayList<>();
		final List<String> errors = new ArrayList<>();
		for (final TableRenameDeclaration declaration : declarations.declarations()) {
			final boolean fromBefore = find(beforeTables, declaration, declaration.from()) != null;
			final boolean fromAfter = find(afterTables, declaration, declaration.from()) != null;
			final boolean toBefore = find(beforeTables, declaration, declaration.to()) != null;
			final boolean toAfter = find(afterTables, declaration, declaration.to()) != null;
			switch (ColumnRenameDeclarations.status(fromBefore, fromAfter, toBefore, toAfter)) {
			case APPLIES -> applied.add(declaration);
			case ALREADY_APPLIED ->
				warnings.add(new Warning(ColumnRenameDeclarations.RENAME_ALREADY_APPLIED, declaration,
						"The table is already named " + declaration.to()
								+ " before the change; remove the declaration: " + declaration));
			case UNUSED -> warnings.add(new Warning(ColumnRenameDeclarations.RENAME_UNUSED, declaration,
					"The table was not found under either name; check the catalog, schema and table names: "
							+ declaration));
			case FROM_REMAINS -> errors
					.add("The renamed table " + declaration.from() + " still exists after the change: " + declaration);
			case TO_EXISTS -> errors.add(
					"The new table name " + declaration.to() + " already exists before the change: " + declaration);
			case TO_MISSING -> errors.add("The table " + declaration.from() + " is removed, but " + declaration.to()
					+ " is not in the changed schema, so the rename would become a DROP: " + declaration);
			}
		}
		if (!errors.isEmpty()) {
			throw new RenameDeclarationException(
					"Table rename declarations contradict the schemas: " + String.join("; ", errors));
		}
		final DbCommonObject<?> copy = applied.isEmpty() ? before : copy(before);
		final List<Table> copyTables = ColumnRenameDeclarations.tables(copy);
		final List<Renamed> renamed = new ArrayList<>();
		for (final TableRenameDeclaration declaration : applied) {
			final Table table = find(copyTables, declaration, declaration.from());
			renamed.add(new Renamed(declaration, find(beforeTables, declaration, declaration.from()), table));
			table.setName(declaration.to());
			addSynonymWarnings(after, declaration, warnings);
		}
		final EqualsHandler remaining = equalsHandler.clone();
		remaining.setColumnRenameDeclarations(declarations.resolve(equalsHandler.getColumnRenameDeclarations()));
		remaining.setTableRenameDeclarations(TableRenameDeclarations.EMPTY);
		return new TableRenames(copy, remaining, renamed, warnings);
	}

	/** A database resolves a synonym by name, so it does not follow the table. */
	private static void addSynonymWarnings(final Object object, final TableRenameDeclaration declaration,
			final List<Warning> warnings) {
		if (object instanceof Catalog catalog) {
			catalog.getSchemas().forEach(schema -> addSynonymWarnings(schema, declaration, warnings));
		} else if (object instanceof Schema schema) {
			for (final Synonym synonym : schema.getSynonyms()) {
				final String target = synonym.getObjectSchemaName() == null ? schema.getName()
						: synonym.getObjectSchemaName();
				if (declaration.from().equals(synonym.getObjectName())
						&& Objects.equals(declaration.schemaName(), target)) {
					warnings.add(new Warning(RENAME_SYNONYM, declaration,
							"The synonym " + synonym.getName() + " still names " + declaration.from()
									+ " after the change: " + declaration));
				}
			}
		} else if (object instanceof Iterable<?> iterable) {
			iterable.forEach(element -> addSynonymWarnings(element, declaration, warnings));
		}
	}

	private static Table find(final List<Table> tables, final TableRenameDeclaration declaration, final String name) {
		for (final Table table : tables) {
			if (name.equals(table.getName()) && declaration.isIn(table)) {
				return table;
			}
		}
		return null;
	}

	/**
	 * Copies the object together with its parents: the catalog and schema names of a
	 * table, and the foreign keys of other tables, come from them.
	 */
	private static DbCommonObject<?> copy(final DbCommonObject<?> object) {
		if (object instanceof Catalog catalog) {
			return catalog.clone();
		}
		if (object instanceof SchemaCollection schemas) {
			return schemas.getParent() == null ? schemas.clone() : ((Catalog) copy(schemas.getParent())).getSchemas();
		}
		if (object instanceof Schema schema) {
			return schema.getParent() == null ? schema.clone()
					: ((SchemaCollection) copy(schema.getParent())).get(schema.getParent().indexOf(schema));
		}
		if (object instanceof TableCollection tables) {
			return tables.getParent() == null ? tables.clone() : ((Schema) copy(tables.getParent())).getTables();
		}
		if (object instanceof Table table) {
			return table.getParent() == null ? table.clone()
					: ((TableCollection) copy(table.getParent())).get(table.getParent().indexOf(table));
		}
		throw new RenameDeclarationException(
				"Table renames need a Catalog, a Schema, a Table or a collection of them: " + object.getClass());
	}
}
