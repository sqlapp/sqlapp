/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.jdbc.transform.MigrationModelViewReferences.Definition;

/**
 * Bulk catalog snapshot; no query is issued per model, column or foreign key.
 */
final class SqliteModelCatalog {
	record Relation(String name, String type, String definition) {
	}

	record Ownership(String token, String definition, String contract, String fingerprint) {
	}

	record Trigger(String name, String table, String definition) {
	}

	/** Table keys of a foreign key. */
	record ForeignKey(String child, String parent) {
	}

	final Map<String, Relation> relations = new HashMap<>();
	final Map<String, Ownership> ownership = new HashMap<>();
	final Set<String> unsafe = new HashSet<>();
	final List<Trigger> triggers = new ArrayList<>();
	final Set<ForeignKey> foreignKeys = new LinkedHashSet<>();
	/** Names of the indexes created by CREATE INDEX, by table key. */
	final Map<String, List<String>> indexes = new HashMap<>();
	final List<Definition> temporaryViews = new ArrayList<>();
	/** Selected outputs whose kind or declared structure changed, with why. */
	final Map<MigrationModel, String> rebuilds = new LinkedHashMap<>();

	static String key(String name) {
		// SQLite's built-in identifier folding is ASCII, not Unicode lower-casing.
		var result = new StringBuilder(name.length());
		for (char c : name.toCharArray())
			result.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
		return result.toString();
	}

	static SqliteModelCatalog read(Connection connection) throws SQLException {
		var result = new SqliteModelCatalog();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT name,type,tbl_name,sql FROM main.sqlite_schema")) {
			while (rows.next()) {
				String name = rows.getString(1), type = rows.getString(2);
				if (type.equals("table") || type.equals("view"))
					result.relations.put(key(name), new Relation(name, type, rows.getString(4)));
				if (type.equals("trigger")) {
					result.unsafe.add(key(rows.getString(3)));
					result.triggers.add(new Trigger(name, rows.getString(3), rows.getString(4)));
				}
				if (type.equals("index") && rows.getString(4) != null)
					result.indexes.computeIfAbsent(key(rows.getString(3)), k -> new ArrayList<>()).add(name);
			}
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT name,type,tbl_name,sql FROM temp.sqlite_schema WHERE type IN ('trigger','view')")) {
			while (rows.next()) {
				if (rows.getString(2).equals("view")) {
					result.temporaryViews.add(new Definition("temp", rows.getString(1), rows.getString(4)));
					continue;
				}
				result.unsafe.add(key(rows.getString(3)));
				result.triggers.add(new Trigger(rows.getString(1), rows.getString(3), rows.getString(4)));
			}
		}
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT m.name,f.\"table\" FROM main.sqlite_schema m JOIN pragma_foreign_key_list(m.name,'main') f WHERE m.type='table'")) {
			while (rows.next()) {
				result.unsafe.add(key(rows.getString(1)));
				result.unsafe.add(key(rows.getString(2)));
				result.foreignKeys.add(new ForeignKey(key(rows.getString(1)), key(rows.getString(2))));
			}
		}
		return result;
	}

	void readOwnership(Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement
						.executeQuery("SELECT output_name,owner_token,definition,contract,fingerprint FROM main.\""
								+ SqliteMigrationModelExecutor.STATE + "\"")) {
			while (rows.next()) {
				var previous = ownership.put(key(rows.getString(1)),
						new Ownership(rows.getString(2), rows.getString(3), rows.getString(4), rows.getString(5)));
				if (previous != null)
					throw new IllegalArgumentException("Duplicate SQLite Transform ownership identity");
			}
		}
	}
}
