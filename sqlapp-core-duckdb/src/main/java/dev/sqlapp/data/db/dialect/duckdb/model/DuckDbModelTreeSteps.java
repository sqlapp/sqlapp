/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-duckdb.
 */
package dev.sqlapp.data.db.dialect.duckdb.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.duckdb.model.DuckDbModelCatalog.Key;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep;

/** Checks the tables that tree steps write against a catalog snapshot. */
final class DuckDbModelTreeSteps {
	private DuckDbModelTreeSteps() {
	}

	private static final Pattern CREATE_TABLE = Pattern
			.compile("^CREATE TABLE (?:" + DuckDbModelCatalog.NAME + "\\.)?" + DuckDbModelCatalog.NAME + "\\s*(?=\\()");
	private static final Pattern CREATE_INDEX = Pattern.compile("^(CREATE (?:UNIQUE )?INDEX " + DuckDbModelCatalog.NAME
			+ " ON )(?:" + DuckDbModelCatalog.NAME + "\\.)?" + DuckDbModelCatalog.NAME + "(?=[\\s(])");

	/**
	 * The tables each step writes, children before the tables they reference.
	 *
	 * @param outputs the selected model outputs
	 */
	static Map<String, List<Key>> check(final DuckDbModelCatalog catalog, final List<MigrationTreeStep> steps,
			final Set<Key> outputs) {
		final Map<String, List<Key>> result = new LinkedHashMap<>();
		for (final MigrationTreeStep step : steps) {
			final List<String> problems = new ArrayList<>();
			final List<Key> tables = new ArrayList<>();
			for (final var write : step.writes()) {
				final Key key = catalog.key(write.schemaName(), write.tableName());
				final var relation = catalog.relations.get(key);
				if (outputs.contains(key)) {
					problems.add(write + " is the output of a model; a table has one writer");
				} else if (relation == null) {
					problems.add(write + " does not exist; a tree step writes only existing tables");
				} else if (relation.view()) {
					problems.add(write + " is a view, not a table");
				} else {
					tables.add(key);
				}
			}
			if (step.replacement() == MigrationTreeStep.Replacement.REPLACE) {
				for (final var foreignKey : catalog.foreignKeys) {
					if (tables.contains(foreignKey.parent()) && !tables.contains(foreignKey.child())) {
						problems.add("foreign key of " + foreignKey.child() + ", which the step does not write, references "
								+ foreignKey.parent() + "; REPLACE is refused");
					}
				}
				for (final var trigger : catalog.triggers) {
					if (tables.contains(trigger.table())) {
						problems.add("trigger " + trigger.name() + " on " + trigger.table()
								+ "; REPLACE deletes only the written tables, so it is refused");
					}
				}
			}
			if (!problems.isEmpty()) {
				throw new IllegalArgumentException("Tree step " + step.name() + " cannot run; the run changes nothing:"
						+ problems.stream().map(p -> System.lineSeparator() + "  " + p).collect(Collectors.joining()));
			}
			result.put(step.name(), childrenFirst(catalog, tables));
		}
		return result;
	}

	private static List<Key> childrenFirst(final DuckDbModelCatalog catalog, final List<Key> tables) {
		final List<Key> order = new ArrayList<>();
		final List<Key> remaining = new ArrayList<>(tables);
		while (!remaining.isEmpty()) {
			// DuckDB adds foreign keys only in CREATE TABLE, so they form no cycle.
			final Key next = remaining.stream()
					.filter(candidate -> catalog.foreignKeys.stream()
							.noneMatch(key -> key.parent().equals(candidate) && !key.child().equals(candidate)
									&& remaining.contains(key.child())))
					.findFirst().orElseThrow(() -> new IllegalStateException(
							"The foreign keys among " + remaining + " form a cycle"));
			order.add(next);
			remaining.remove(next);
		}
		return order;
	}

	/**
	 * Tables whose rows DELETE cannot remove. DuckDB checks a foreign key against
	 * the rows committed before the transaction, so referenced rows cannot be
	 * deleted even after the referencing rows were. These tables, and the ones that
	 * reference them, are emptied by creating them again.
	 */
	static Set<Key> recreated(final DuckDbModelCatalog catalog, final List<Key> tables) {
		final Set<Key> result = new HashSet<>();
		for (final var foreignKey : catalog.foreignKeys) {
			if (tables.contains(foreignKey.parent())) {
				result.add(foreignKey.parent());
				result.add(foreignKey.child());
			}
		}
		return result;
	}

	/**
	 * Statements that create the tables again, parents first, with their indexes
	 * and comments, from the definitions DuckDB keeps.
	 *
	 * @param childrenFirst the tables, children first
	 */
	static List<String> createStatements(final Connection connection, final DuckDbModelCatalog catalog,
			final List<Key> childrenFirst, final java.util.function.UnaryOperator<String> identifier)
			throws SQLException {
		final List<String> result = new ArrayList<>();
		for (final Key table : childrenFirst.reversed()) {
			// DuckDB leaves out the schema main, which need not be the current one.
			result.add(qualify(CREATE_TABLE, "CREATE TABLE ", 2, table, catalog.relations.get(table).sql(), identifier));
		}
		final String selected = childrenFirst.stream()
				.map(table -> "(" + DuckDbModelCatalog.literal(table.schema()) + ", "
						+ DuckDbModelCatalog.literal(table.name()) + ")")
				.collect(Collectors.joining(", ", " WHERE database_name = current_database()"
						+ " AND (lower(schema_name), lower(table_name)) IN (", ")"));
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT 0 AS kind, schema_name, table_name, index_name, sql, comment"
						+ " FROM duckdb_indexes()" + selected
						+ " UNION ALL SELECT 1, schema_name, table_name, NULL, NULL, comment FROM duckdb_tables()"
						+ selected + " AND comment IS NOT NULL"
						+ " UNION ALL SELECT 2, schema_name, table_name, column_name, NULL, comment"
						+ " FROM duckdb_columns()" + selected + " AND comment IS NOT NULL ORDER BY 1, 2, 3, 4")) {
			while (rows.next()) {
				final Key table = Key.of(rows.getString(2), rows.getString(3));
				final String schema = identifier.apply(rows.getString(2)) + ".";
				final String relation = schema + identifier.apply(rows.getString(3));
				final String comment = rows.getString(6);
				final String target = switch (rows.getInt(1)) {
				case 0 -> {
					result.add(qualify(CREATE_INDEX, null, 4, table, rows.getString(5), identifier));
					yield "INDEX " + schema + identifier.apply(rows.getString(4));
				}
				case 1 -> "TABLE " + relation;
				default -> "COLUMN " + relation + "." + identifier.apply(rows.getString(4));
				};
				if (comment != null) {
					result.add("COMMENT ON " + target + " IS " + DuckDbModelCatalog.literal(comment));
				}
			}
		}
		return result;
	}

	/** Names the schema of the table in a definition that DuckDB printed. */
	private static String qualify(final Pattern pattern, final String prefix, final int nameGroup, final Key table,
			final String sql, final java.util.function.UnaryOperator<String> identifier) {
		final var matcher = pattern.matcher(String.valueOf(sql));
		if (!matcher.find()) {
			throw new IllegalArgumentException(
					"REPLACE cannot create " + table + " again from its definition in this DuckDB version");
		}
		return (prefix == null ? matcher.group(1) : prefix) + identifier.apply(table.schema()) + "."
				+ matcher.group(nameGroup) + sql.substring(matcher.end());
	}
}
