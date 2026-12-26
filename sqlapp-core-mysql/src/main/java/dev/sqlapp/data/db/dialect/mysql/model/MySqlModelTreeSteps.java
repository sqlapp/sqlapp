/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BinaryOperator;

import dev.sqlapp.data.db.dialect.mysql.model.MySqlModelCatalog.Name;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep;

/** Set-based catalog checks for tables written by MySQL tree steps. */
final class MySqlModelTreeSteps {
	record StepTable(Name key, String database, String table, String relation) {
	}

	private record CatalogRow(String database, String table, String type, String engine) {
	}

	private MySqlModelTreeSteps() {
	}

	static List<StepTable> resolve(Connection connection, MigrationTreeStep step, String defaultDatabase, boolean fold,
			BinaryOperator<String> qualified, List<String> problems) throws SQLException {
		List<Name> requestedKeys = new ArrayList<>();
		Map<Name, String> requestedNames = new LinkedHashMap<>();
		for (var write : step.writes()) {
			String db = write.schemaName() == null ? defaultDatabase : write.schemaName();
			Name key = new Name(db, write.tableName()).normalized(fold);
			if (AbstractMySqlFamilyMigrationModelExecutor.STATE.equalsIgnoreCase(write.tableName())) {
				problems.add(qualified.apply(db, write.tableName()) + " is a reserved Transform state table");
				continue;
			}
			requestedKeys.add(key);
			requestedNames.put(key, qualified.apply(db, write.tableName()));
		}
		if (requestedKeys.isEmpty())
			return List.of();
		Map<Name, CatalogRow> found = new LinkedHashMap<>();
		query(connection,
				"SELECT TABLE_SCHEMA,TABLE_NAME,TABLE_TYPE,ENGINE FROM INFORMATION_SCHEMA.TABLES WHERE "
						+ condition(requestedKeys, "TABLE_SCHEMA", "TABLE_NAME", fold),
				requestedKeys, rows -> {
					String db = rows.getString(1), tbl = rows.getString(2);
					found.put(new Name(db, tbl).normalized(fold),
							new CatalogRow(db, tbl, rows.getString(3), rows.getString(4)));
				});
		List<StepTable> result = new ArrayList<>();
		for (var entry : requestedNames.entrySet()) {
			CatalogRow row = found.get(entry.getKey());
			if (row == null) {
				problems.add(entry.getValue() + " does not exist; a tree step writes only existing tables");
				continue;
			}
			if (!"BASE TABLE".equals(row.type())) {
				problems.add(entry.getValue() + " is not a base table (type " + row.type() + ")");
				continue;
			}
			if (!"InnoDB".equalsIgnoreCase(row.engine())) {
				problems.add(entry.getValue()
						+ " is not an InnoDB table; MySQL tree steps require transactional InnoDB tables");
				continue;
			}
			result.add(new StepTable(entry.getKey(), row.database(), row.table(),
					qualified.apply(row.database(), row.table())));
		}
		return result;
	}

	static List<StepTable> replacementOrder(Connection connection, List<StepTable> tables, boolean fold,
			BinaryOperator<String> qualified, List<String> problems) throws SQLException {
		if (tables.isEmpty())
			return List.of();
		List<Name> keys = tables.stream().map(StepTable::key).toList();
		Map<Name, StepTable> byKey = new LinkedHashMap<>();
		tables.forEach(t -> byKey.put(t.key(), t));

		// 1. Incoming foreign keys from tables outside writes.
		query(connection,
				"SELECT DISTINCT TABLE_SCHEMA,TABLE_NAME,CONSTRAINT_NAME,REFERENCED_TABLE_SCHEMA,REFERENCED_TABLE_NAME"
						+ " FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE WHERE "
						+ condition(keys, "REFERENCED_TABLE_SCHEMA", "REFERENCED_TABLE_NAME", fold)
						+ " ORDER BY TABLE_SCHEMA,TABLE_NAME,CONSTRAINT_NAME",
				keys, rows -> {
					Name child = new Name(rows.getString(1), rows.getString(2)).normalized(fold);
					if (!byKey.containsKey(child)) {
						problems.add("foreign key " + rows.getString(3) + " of "
								+ qualified.apply(rows.getString(1), rows.getString(2)) + " references "
								+ qualified.apply(rows.getString(4), rows.getString(5))
								+ ", which is not written by the step; REPLACE deletes only the written tables, so it is refused");
					}
				});

		// 2. Triggers on any written table.
		query(connection,
				"SELECT EVENT_OBJECT_SCHEMA,EVENT_OBJECT_TABLE,TRIGGER_NAME FROM INFORMATION_SCHEMA.TRIGGERS WHERE "
						+ condition(keys, "EVENT_OBJECT_SCHEMA", "EVENT_OBJECT_TABLE", fold)
						+ " ORDER BY EVENT_OBJECT_SCHEMA,EVENT_OBJECT_TABLE,TRIGGER_NAME",
				keys, rows -> problems.add("trigger " + rows.getString(3) + " on "
						+ qualified.apply(rows.getString(1), rows.getString(2))
						+ "; REPLACE deletes only the written tables, so it is refused"));

		// 3. Foreign keys among the written tables: child -> parents.
		Map<Name, Set<Name>> parents = new LinkedHashMap<>();
		tables.forEach(t -> parents.put(t.key(), new LinkedHashSet<>()));
		query(connection,
				"SELECT DISTINCT TABLE_SCHEMA,TABLE_NAME,REFERENCED_TABLE_SCHEMA,REFERENCED_TABLE_NAME"
						+ " FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE WHERE REFERENCED_TABLE_NAME IS NOT NULL AND ("
						+ condition(keys, "TABLE_SCHEMA", "TABLE_NAME", fold) + ")",
				keys, rows -> {
					Name child = new Name(rows.getString(1), rows.getString(2)).normalized(fold);
					Name parent = new Name(rows.getString(3), rows.getString(4)).normalized(fold);
					if (byKey.containsKey(child) && byKey.containsKey(parent) && !child.equals(parent))
						parents.get(child).add(parent);
				});

		// Children first: a table goes once no remaining table references it.
		List<StepTable> order = new ArrayList<>();
		Set<Name> remaining = new LinkedHashSet<>(byKey.keySet());
		while (!remaining.isEmpty()) {
			Name next = remaining.stream()
					.filter(candidate -> remaining.stream()
							.noneMatch(other -> !other.equals(candidate) && parents.get(other).contains(candidate)))
					.findFirst().orElse(null);
			if (next == null) {
				problems.add("the foreign keys among "
						+ remaining.stream().map(k -> byKey.get(k).relation()).toList()
						+ " form a cycle, which REPLACE does not support yet");
				break;
			}
			order.add(byKey.get(next));
			remaining.remove(next);
		}
		return order;
	}

	private static String condition(List<Name> names, String database, String table, boolean fold) {
		if (fold) {
			database = "LOWER(" + database + ")";
			table = "LOWER(" + table + ")";
		}
		return String.join(" OR ", Collections.nCopies(names.size(), "(" + database + "=? AND " + table + "=?)"));
	}

	@FunctionalInterface
	private interface Row {
		void accept(java.sql.ResultSet rows) throws SQLException;
	}

	private static void query(Connection connection, String sql, List<Name> names, Row consumer) throws SQLException {
		try (var statement = connection.prepareStatement(sql)) {
			int i = 1;
			for (var name : names) {
				statement.setString(i++, name.database());
				statement.setString(i++, name.table());
			}
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					consumer.accept(rows);
			}
		}
	}
}
