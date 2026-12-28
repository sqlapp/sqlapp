/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import dev.sqlapp.data.schemas.migration.MigrationTreeStep;

/** Checks the tables that tree steps write against a catalog snapshot. */
final class SqliteModelTreeSteps {
	private SqliteModelTreeSteps() {
	}

	/**
	 * Keys of the tables each step writes, in the order REPLACE deletes them.
	 *
	 * @param outputs keys of the selected model outputs
	 */
	static Map<String, List<String>> check(SqliteModelCatalog catalog, List<MigrationTreeStep> steps,
			Set<String> outputs) {
		Map<String, List<String>> result = new LinkedHashMap<>();
		for (var step : steps) {
			List<String> problems = new ArrayList<>();
			Set<String> tables = new LinkedHashSet<>();
			for (var write : step.writes()) {
				String key = SqliteModelCatalog.key(write.tableName());
				var relation = catalog.relations.get(key);
				if (write.schemaName() != null && !SqliteModelCatalog.key(write.schemaName()).equals("main"))
					problems.add(write + " is not in the main database");
				else if (outputs.contains(key))
					problems.add(write + " is the output of a model; a table has one writer");
				else if (relation == null)
					problems.add(write + " does not exist; a tree step writes only existing tables");
				else if (key.equals(SqliteMigrationModelExecutor.STATE) || key.startsWith("sqlite_"))
					problems.add(write + " is a reserved table");
				else if (!relation.type().equals("table") || relation.definition() == null
						|| relation.definition().stripLeading().matches("(?is)^CREATE\\s+VIRTUAL\\b.*"))
					problems.add(write + " is not an ordinary table");
				else
					tables.add(key);
			}
			List<String> order = List.copyOf(tables);
			if (step.replacement() == MigrationTreeStep.Replacement.REPLACE && problems.isEmpty())
				order = replacementOrder(catalog, tables, problems);
			if (!problems.isEmpty())
				throw new IllegalArgumentException("Tree step " + step.name() + " cannot run; the run changes nothing:"
						+ problems.stream().map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
			result.put(step.name(), order);
		}
		return result;
	}

	/** Children first; refuses what lets the delete reach other tables. */
	private static List<String> replacementOrder(SqliteModelCatalog catalog, Set<String> tables,
			List<String> problems) {
		for (var trigger : catalog.triggers)
			if (tables.contains(SqliteModelCatalog.key(trigger.table())))
				problems.add("trigger " + trigger.name() + " on " + trigger.table()
						+ "; REPLACE deletes only the written tables, so it is refused");
		for (var foreignKey : catalog.foreignKeys)
			if (tables.contains(foreignKey.parent()) && !tables.contains(foreignKey.child()))
				problems.add("foreign key of " + foreignKey.child() + ", which the step does not write, references "
						+ foreignKey.parent() + "; REPLACE is refused");
		List<String> order = new ArrayList<>();
		Set<String> remaining = new LinkedHashSet<>(tables);
		while (!remaining.isEmpty()) {
			String next = remaining.stream()
					.filter(candidate -> catalog.foreignKeys.stream()
							.noneMatch(key -> key.parent().equals(candidate) && !key.child().equals(candidate)
									&& remaining.contains(key.child())))
					.findFirst().orElse(null);
			if (next == null) {
				problems.add("the foreign keys among " + remaining + " form a cycle, which REPLACE does not support");
				break;
			}
			order.add(next);
			remaining.remove(next);
		}
		return order;
	}
}
