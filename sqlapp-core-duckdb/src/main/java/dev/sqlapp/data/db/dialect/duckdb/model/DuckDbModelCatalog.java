/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-duckdb.
 */
package dev.sqlapp.data.db.dialect.duckdb.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import dev.sqlapp.jdbc.transform.MigrationModelViewReferences.Definition;

/**
 * Bulk snapshot of the current DuckDB database for structural rebuilds and tree
 * steps; no query is issued per table or view.
 */
final class DuckDbModelCatalog {
	/** Schema and name of a relation, folded as DuckDB compares identifiers. */
	record Key(String schema, String name) {
		static Key of(final String schema, final String name) {
			return new Key(fold(schema), fold(name));
		}

		@Override
		public String toString() {
			return schema + "." + name;
		}
	}

	/** Columns, primary key and length checks of a table, or a view. */
	record Relation(boolean view, String sql, List<String> structure) {
	}

	record ForeignKey(Key child, Key parent) {
	}

	record Trigger(Key table, String name, String sql) {
	}

	/** Separates column names in one string; it cannot appear in SQL text. */
	private static final char SEPARATOR = (char) 31;

	static final String NAME = "(\"(?:[^\"]|\"\")+\"|[^\\s.(\"]+)";
	/**
	 * constraint_text, since duckdb_constraints() has no referenced_table before
	 * 1.1.
	 */
	private static final Pattern REFERENCES = Pattern.compile("\\bREFERENCES\\s+(?:" + NAME + "\\.)?" + NAME + "\\s*\\(",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern LENGTH_CHECK = Pattern.compile("length\\(.*\\)\\s*<=\\s*(\\d+)",
			Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	final String database;
	final String currentSchema;
	final Map<Key, Relation> relations = new HashMap<>();
	final List<Definition> temporaryViews = new ArrayList<>();
	final List<ForeignKey> foreignKeys = new ArrayList<>();
	final List<Trigger> triggers = new ArrayList<>();
	/** What a DROP of a relation loses, described, by relation. */
	final Map<Key, List<String>> attached = new HashMap<>();

	private DuckDbModelCatalog(final String database, final String currentSchema) {
		this.database = database;
		this.currentSchema = currentSchema;
	}

	static String fold(final String name) {
		return name.toLowerCase(Locale.ROOT);
	}

	Key key(final String schema, final String name) {
		return Key.of(schema == null ? currentSchema : schema, name);
	}

	static String column(final String name, final String type, final boolean notNull) {
		return fold(name) + " " + type + (notNull ? " NOT NULL" : "");
	}

	static String primaryKey(final List<String> names) {
		return "PRIMARY KEY " + names.stream().map(DuckDbModelCatalog::fold).toList();
	}

	static String lengthCheck(final String column, final long length) {
		return "length " + fold(column) + " <= " + length;
	}

	static DuckDbModelCatalog read(final Connection connection) throws SQLException {
		final DuckDbModelCatalog result;
		final boolean triggers;
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT current_database(), current_schema(), EXISTS (SELECT 1"
						+ " FROM duckdb_functions() WHERE function_name = 'duckdb_triggers')")) {
			rows.next();
			result = new DuckDbModelCatalog(rows.getString(1), rows.getString(2));
			// DuckDB has triggers since 2.0.
			triggers = rows.getBoolean(3);
		}
		result.readRelations(connection, "");
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT view_name, sql FROM duckdb_views()"
						+ " WHERE temporary AND NOT internal ORDER BY view_name")) {
			while (rows.next()) {
				result.temporaryViews.add(new Definition("temp", rows.getString(1), rows.getString(2)));
			}
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT schema_name, table_name, constraint_text"
						+ " FROM duckdb_constraints() WHERE database_name = current_database()"
						+ " AND constraint_type = 'FOREIGN KEY'")) {
			while (rows.next()) {
				final var matcher = REFERENCES.matcher(String.valueOf(rows.getString(3)));
				if (!matcher.find()) {
					throw new IllegalArgumentException("Cannot read the DuckDB foreign key of " + rows.getString(1)
							+ "." + rows.getString(2));
				}
				final String schema = matcher.group(1) == null ? rows.getString(1) : unquote(matcher.group(1));
				result.foreignKeys.add(new ForeignKey(Key.of(rows.getString(1), rows.getString(2)),
						Key.of(schema, unquote(matcher.group(2)))));
			}
		}
		if (triggers) {
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT schema_name, table_name, trigger_name, sql"
							+ " FROM duckdb_triggers() WHERE database_name = current_database() ORDER BY 1, 2, 3")) {
				while (rows.next()) {
					final Key table = Key.of(rows.getString(1), rows.getString(2));
					result.triggers.add(new Trigger(table, rows.getString(3), rows.getString(4)));
					result.attach(table, "trigger " + rows.getString(3));
				}
			}
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT schema_name, table_name, 'index ' || index_name AS lost"
						+ " FROM duckdb_indexes() WHERE database_name = current_database()"
						+ " UNION ALL SELECT schema_name, table_name, 'comment on column ' || column_name"
						+ " FROM duckdb_columns() WHERE database_name = current_database() AND comment IS NOT NULL"
						+ " UNION ALL SELECT schema_name, table_name, 'table comment' FROM duckdb_tables()"
						+ " WHERE database_name = current_database() AND comment IS NOT NULL"
						+ " AND NOT starts_with(comment, '" + DuckDbMigrationModelExecutor.FINGERPRINT_PREFIX + "')"
						+ " UNION ALL SELECT schema_name, view_name, 'view comment' FROM duckdb_views()"
						+ " WHERE database_name = current_database() AND comment IS NOT NULL ORDER BY 1, 2, 3")) {
			while (rows.next()) {
				result.attach(Key.of(rows.getString(1), rows.getString(2)), rows.getString(3));
			}
		}
		return result;
	}

	private void attach(final Key relation, final String lost) {
		attached.computeIfAbsent(relation, key -> new ArrayList<>()).add(lost);
	}

	/** Reads one relation again after a build and records it. */
	Relation refresh(final Connection connection, final Key key) throws SQLException {
		relations.remove(key);
		readRelations(connection, " AND lower(schema_name) = " + literal(key.schema()).replace("%", "%%")
				+ " AND lower(%s) = " + literal(key.name()).replace("%", "%%"));
		return relations.get(key);
	}

	private void readRelations(final Connection connection, final String filter) throws SQLException {
		final String tables = filter.formatted("table_name");
		final Map<Key, List<String>> structures = new HashMap<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT schema_name, table_name, column_name, data_type,"
						+ " is_nullable FROM duckdb_columns() WHERE database_name = current_database() AND NOT internal"
						+ tables + " ORDER BY schema_name, table_name, column_index")) {
			while (rows.next()) {
				structures.computeIfAbsent(Key.of(rows.getString(1), rows.getString(2)), key -> new ArrayList<>())
						.add(column(rows.getString(3), rows.getString(4), !rows.getBoolean(5)));
			}
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT schema_name, table_name, constraint_type, constraint_text,"
						+ " array_to_string(constraint_column_names, chr(31)) FROM duckdb_constraints()"
						+ " WHERE database_name = current_database() AND constraint_type IN ('PRIMARY KEY', 'CHECK',"
						+ " 'UNIQUE')" + tables + " ORDER BY schema_name, table_name, constraint_index")) {
			while (rows.next()) {
				final var structure = structures.computeIfAbsent(Key.of(rows.getString(1), rows.getString(2)),
						key -> new ArrayList<>());
				final String columns = String.valueOf(rows.getString(5));
				final var length = LENGTH_CHECK.matcher(String.valueOf(rows.getString(4)));
				structure.add(switch (rows.getString(3)) {
				case "PRIMARY KEY" -> primaryKey(List.of(columns.split(String.valueOf(SEPARATOR))));
				case "CHECK" -> length.find() ? lengthCheck(columns, Long.parseLong(length.group(1)))
						: rows.getString(4);
				default -> rows.getString(4);
				});
			}
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT schema_name, table_name, sql, FALSE FROM duckdb_tables()"
						+ " WHERE database_name = current_database() AND NOT internal" + tables
						+ " UNION ALL SELECT schema_name, view_name, sql, TRUE FROM duckdb_views()"
						+ " WHERE database_name = current_database() AND NOT internal"
						+ filter.formatted("view_name"))) {
			while (rows.next()) {
				final Key key = Key.of(rows.getString(1), rows.getString(2));
				relations.put(key, new Relation(rows.getBoolean(4), rows.getString(3), sorted(
						rows.getBoolean(4) ? List.of() : structures.getOrDefault(key, List.of()))));
			}
		}
	}

	/** Order of columns and constraints does not make another structure. */
	static List<String> sorted(final List<String> structure) {
		return structure.stream().sorted().toList();
	}

	static String literal(final String value) {
		return "'" + value.replace("'", "''") + "'";
	}

	private static String unquote(final String name) {
		return name.startsWith("\"") ? name.substring(1, name.length() - 1).replace("\"\"", "\"") : name;
	}
}
