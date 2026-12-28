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
public class MySqlModelRebuild {
	/** Qualified relation used by product-specific loss readers. */
	protected record Relation(String database, String table) { }

	/** Creates a fresh inventory for one metadata snapshot. */
	protected MySqlModelRebuild() { }

	/** Database-specific sources use the same column labels as TABLE_PRIVILEGES. */
	protected String tablePrivilegesSource() { return "INFORMATION_SCHEMA.TABLE_PRIVILEGES"; }
	/** Database-specific sources use the same column labels as COLUMN_PRIVILEGES. */
	protected String columnPrivilegesSource() { return "INFORMATION_SCHEMA.COLUMN_PRIVILEGES"; }
	/** Supplements loss metadata absent from the compatibility catalogs. */
	protected void readAdditionalLosses(Connection connection, List<Relation> relations, boolean fold) throws SQLException { }
	/** Adds a loss without changing the shared rebuild ordering and validation. */
	protected final void addLoss(String database, String table, boolean fold, String loss) {
		losses.computeIfAbsent(new Name(database, table).normalized(fold), ignored -> new ArrayList<>()).add(loss);
	}

	/** Adds a parent-to-child view dependency edge for products without VIEW_TABLE_USAGE. */
	protected final void addDependency(String parentDatabase, String parentTable, String childDatabase,
			String childTable, boolean fold) {
		Name parent = new Name(parentDatabase, parentTable).normalized(fold);
		Name child = new Name(childDatabase, childTable).normalized(fold);
		if (!parent.equals(child))
			children.computeIfAbsent(parent, ignored -> new LinkedHashSet<>()).add(child);
	}
	record Node(Name key, String database, String table, String type) {
		boolean isView() {
			return "VIEW".equals(type);
		}
	}

	private final Map<Name, Node> nodes = new LinkedHashMap<>();
	private final Map<Name, Set<Name>> children = new HashMap<>();
	private final Map<Name, List<String>> losses = new HashMap<>();
	private final Map<Name, List<String>> incomingForeignKeys = new HashMap<>();

	final MySqlModelRebuild read(Connection connection, List<Name> targets, boolean fold) throws SQLException {
		var result = this;
		if (targets.isEmpty())
			return result;
		readDependencies(connection, fold);
		// Collect every relation reachable from targets (targets + all transitive dependent views).
		var affected = new LinkedHashSet<Name>();
		for (var target : targets)
			result.collectReachable(target.normalized(fold), affected);
		var affectedList = new ArrayList<>(affected);
		readRelationsAndLosses(connection, affectedList, fold);
		readAdditionalLosses(connection, affectedList.stream().map(n -> new Relation(n.database(), n.table())).toList(), fold);
		return result;
	}

	/** Reads exact dependencies, when the product has a dependency catalog. */
	protected void readDependencies(Connection connection, boolean fold) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT VIEW_SCHEMA,VIEW_NAME,TABLE_SCHEMA,TABLE_NAME FROM INFORMATION_SCHEMA.VIEW_TABLE_USAGE"
								+ " WHERE VIEW_SCHEMA NOT IN ('mysql','information_schema','performance_schema','sys')"
								+ " ORDER BY VIEW_SCHEMA,VIEW_NAME,TABLE_SCHEMA,TABLE_NAME")) {
			while (rows.next()) {
				Name child = new Name(rows.getString(1), rows.getString(2)).normalized(fold);
				Name parent = new Name(rows.getString(3), rows.getString(4)).normalized(fold);
				if (!parent.equals(child))
					children.computeIfAbsent(parent, ignored -> new LinkedHashSet<>()).add(child);
			}
		}
	}

	private void readRelationsAndLosses(Connection connection, List<Name> affectedList, boolean fold) throws SQLException {
		var result = this;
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
				"SELECT TABLE_SCHEMA,TABLE_NAME,GRANTEE,PRIVILEGE_TYPE FROM " + tablePrivilegesSource() + " WHERE "
						+ condition(affectedList, "TABLE_SCHEMA", "TABLE_NAME", fold)
						+ " ORDER BY TABLE_SCHEMA,TABLE_NAME,GRANTEE,PRIVILEGE_TYPE",
				affectedList, rows -> {
					Name key = new Name(rows.getString(1), rows.getString(2)).normalized(fold);
					result.losses.computeIfAbsent(key, ignored -> new ArrayList<>())
							.add("privilege " + rows.getString(4) + " for " + rows.getString(3));
				});
		query(connection,
				"SELECT TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,GRANTEE,PRIVILEGE_TYPE FROM " + columnPrivilegesSource() + " WHERE "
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
