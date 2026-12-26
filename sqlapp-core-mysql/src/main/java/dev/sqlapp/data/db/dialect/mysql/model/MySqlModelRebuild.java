/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.mysql.model.MySqlModelCatalog.Name;

/**
 * Set-based, server-local view dependency and loss inventory for MySQL 8.0+
 * structural rebuilds; never executes DDL.
 */
final class MySqlModelRebuild {
	record Node(Name key, String database, String table, String type) {
		boolean isView() {
			return "VIEW".equals(type);
		}
	}

	private final Map<Name, Node> nodes = new LinkedHashMap<>();
	private final Map<Name, Set<Name>> children = new HashMap<>();
	private final Map<Name, List<String>> losses = new HashMap<>();
	private final Map<Name, List<String>> incomingForeignKeys = new HashMap<>();

	static MySqlModelRebuild read(Connection connection, List<Name> targets, boolean fold) throws SQLException {
		var result = new MySqlModelRebuild();
		if (targets.isEmpty())
			return result;
		// 1. Read all non-system view-to-table/view dependency edges in one query.
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT VIEW_SCHEMA,VIEW_NAME,TABLE_SCHEMA,TABLE_NAME FROM INFORMATION_SCHEMA.VIEW_TABLE_USAGE"
								+ " WHERE VIEW_SCHEMA NOT IN ('mysql','information_schema','performance_schema','sys')"
								+ " ORDER BY VIEW_SCHEMA,VIEW_NAME,TABLE_SCHEMA,TABLE_NAME")) {
			while (rows.next()) {
				Name child = new Name(rows.getString(1), rows.getString(2)).normalized(fold);
				Name parent = new Name(rows.getString(3), rows.getString(4)).normalized(fold);
				if (!parent.equals(child))
					result.children.computeIfAbsent(parent, ignored -> new LinkedHashSet<>()).add(child);
			}
		}
		// Collect every relation reachable from targets (targets + all transitive dependent views).
		var affected = new LinkedHashSet<Name>();
		for (var target : targets)
			result.collectReachable(target.normalized(fold), affected);
		var affectedList = new ArrayList<>(affected);
		// 2. Read actual relation names and types for the affected set.
		query(connection,
				"SELECT TABLE_SCHEMA,TABLE_NAME,TABLE_TYPE FROM INFORMATION_SCHEMA.TABLES WHERE "
						+ condition(affectedList, "TABLE_SCHEMA", "TABLE_NAME", fold)
						+ " ORDER BY TABLE_SCHEMA,TABLE_NAME",
				affectedList, rows -> {
					String db = rows.getString(1), tbl = rows.getString(2), type = rows.getString(3);
					Name key = new Name(db, tbl).normalized(fold);
					result.nodes.put(key, new Node(key, db, tbl, type));
				});
		// 3. Read non-PRIMARY indexes that will be lost.
		query(connection,
				"SELECT DISTINCT TABLE_SCHEMA,TABLE_NAME,INDEX_NAME FROM INFORMATION_SCHEMA.STATISTICS"
						+ " WHERE INDEX_NAME <> 'PRIMARY' AND ("
						+ condition(affectedList, "TABLE_SCHEMA", "TABLE_NAME", fold)
						+ ") ORDER BY TABLE_SCHEMA,TABLE_NAME,INDEX_NAME",
				affectedList, rows -> {
					Name key = new Name(rows.getString(1), rows.getString(2)).normalized(fold);
					result.losses.computeIfAbsent(key, ignored -> new ArrayList<>())
							.add("index " + rows.getString(3));
				});
		// 4. Read non-PRIMARY constraints (UNIQUE, CHECK, etc.) that will be lost.
		query(connection,
				"SELECT TABLE_SCHEMA,TABLE_NAME,CONSTRAINT_TYPE,CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS"
						+ " WHERE CONSTRAINT_TYPE <> 'PRIMARY KEY' AND ("
						+ condition(affectedList, "TABLE_SCHEMA", "TABLE_NAME", fold)
						+ ") ORDER BY TABLE_SCHEMA,TABLE_NAME,CONSTRAINT_TYPE,CONSTRAINT_NAME",
				affectedList, rows -> {
					Name key = new Name(rows.getString(1), rows.getString(2)).normalized(fold);
					result.losses.computeIfAbsent(key, ignored -> new ArrayList<>())
							.add(rows.getString(3).toLowerCase(Locale.ROOT) + " constraint " + rows.getString(4));
				});
		// 5. Read non-empty column comments that will be lost.
		query(connection,
				"SELECT TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS"
						+ " WHERE COLUMN_COMMENT <> '' AND ("
						+ condition(affectedList, "TABLE_SCHEMA", "TABLE_NAME", fold)
						+ ") ORDER BY TABLE_SCHEMA,TABLE_NAME,ORDINAL_POSITION",
				affectedList, rows -> {
					Name key = new Name(rows.getString(1), rows.getString(2)).normalized(fold);
					result.losses.computeIfAbsent(key, ignored -> new ArrayList<>())
							.add("column comment on " + rows.getString(3));
				});
		// 6. Read table and column privileges that will be lost.
		query(connection,
				"SELECT TABLE_SCHEMA,TABLE_NAME,GRANTEE,PRIVILEGE_TYPE FROM INFORMATION_SCHEMA.TABLE_PRIVILEGES WHERE "
						+ condition(affectedList, "TABLE_SCHEMA", "TABLE_NAME", fold)
						+ " ORDER BY TABLE_SCHEMA,TABLE_NAME,GRANTEE,PRIVILEGE_TYPE",
				affectedList, rows -> {
					Name key = new Name(rows.getString(1), rows.getString(2)).normalized(fold);
					result.losses.computeIfAbsent(key, ignored -> new ArrayList<>())
							.add("privilege " + rows.getString(4) + " for " + rows.getString(3));
				});
		query(connection,
				"SELECT TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,GRANTEE,PRIVILEGE_TYPE FROM INFORMATION_SCHEMA.COLUMN_PRIVILEGES WHERE "
						+ condition(affectedList, "TABLE_SCHEMA", "TABLE_NAME", fold)
						+ " ORDER BY TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,GRANTEE,PRIVILEGE_TYPE",
				affectedList, rows -> {
					Name key = new Name(rows.getString(1), rows.getString(2)).normalized(fold);
					result.losses.computeIfAbsent(key, ignored -> new ArrayList<>())
							.add("column privilege " + rows.getString(5) + " on " + rows.getString(3) + " for "
									+ rows.getString(4));
				});
		// 7. Read incoming foreign keys referencing any affected table.
		query(connection,
				"SELECT DISTINCT REFERENCED_TABLE_SCHEMA,REFERENCED_TABLE_NAME,TABLE_SCHEMA,TABLE_NAME,CONSTRAINT_NAME"
						+ " FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE WHERE "
						+ condition(affectedList, "REFERENCED_TABLE_SCHEMA", "REFERENCED_TABLE_NAME", fold)
						+ " ORDER BY TABLE_SCHEMA,TABLE_NAME,CONSTRAINT_NAME",
				affectedList, rows -> {
					Name referenced = new Name(rows.getString(1), rows.getString(2)).normalized(fold);
					result.incomingForeignKeys.computeIfAbsent(referenced, ignored -> new ArrayList<>())
							.add(rows.getString(3) + "." + rows.getString(4) + " (" + rows.getString(5) + ")");
				});
		return result;
	}

	private void collectReachable(Name current, Set<Name> visited) {
		if (!visited.add(current))
			return;
		for (var child : children.getOrDefault(current, Set.of()))
			collectReachable(child, visited);
	}

	List<Node> dependentsFirst(Name target) {
		var order = new ArrayList<Node>();
		visit(target, new LinkedHashSet<>(), new LinkedHashSet<>(), order);
		return List.copyOf(order);
	}

	private void visit(Name current, Set<Name> visiting, Set<Name> done, List<Node> order) {
		if (done.contains(current))
			return;
		if (!visiting.add(current))
			throw new IllegalArgumentException(
					"MySQL rebuild dependency cycle at " + current.database() + "." + current.table());
		for (var child : children.getOrDefault(current, Set.of()))
			visit(child, visiting, done, order);
		visiting.remove(current);
		var node = nodes.get(current);
		if (node == null)
			throw new IllegalArgumentException(
					"MySQL rebuild dependency metadata is incomplete for " + current.database() + "." + current.table());
		done.add(current);
		order.add(node);
	}

	List<String> losses(Name key) {
		return losses.getOrDefault(key, List.of());
	}

	List<String> incomingForeignKeys(Name key) {
		return incomingForeignKeys.getOrDefault(key, List.of());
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
