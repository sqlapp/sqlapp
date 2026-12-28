/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import dev.sqlapp.data.schemas.migration.MigrationTreeStep;

/** Catalog checks for the tables that tree steps write, batched per step. */
final class SqlServerModelTreeSteps {
	/** A table a step writes, as the catalog names it. */
	record StepTable(int id, int schemaId, String schema, String name, String relation) {
	}

	private SqlServerModelTreeSteps() {
	}

	/**
	 * Resolves the written tables of a step. Each must be an existing user table
	 * that sqlapp can lock; problems are added rather than thrown.
	 */
	static List<StepTable> resolve(Connection connection, MigrationTreeStep step, String defaultSchema,
			java.util.function.BinaryOperator<String> qualified, List<String> problems) throws SQLException {
		List<StepTable> tables = new ArrayList<>();
		for (MigrationTreeStep.TableName table : step.writes()) {
			String schema = table.schemaName() == null ? defaultSchema : table.schemaName();
			try (var statement = connection.prepareStatement(
					"SELECT o.object_id,o.schema_id,s.name,o.name,o.type,COALESCE(t.is_memory_optimized,0)"
							+ " FROM sys.objects o JOIN sys.schemas s ON s.schema_id=o.schema_id"
							+ " LEFT JOIN sys.tables t ON t.object_id=o.object_id WHERE s.name=? AND o.name=?")) {
				statement.setString(1, schema);
				statement.setString(2, table.tableName());
				try (var rows = statement.executeQuery()) {
					String requested = qualified.apply(schema, table.tableName());
					if (!rows.next()) {
						problems.add(requested + " does not exist; a tree step writes only existing tables");
						continue;
					}
					if (!"U".equals(rows.getString(5).trim())) {
						problems.add(requested + " is not a user table (type " + rows.getString(5).trim() + ")");
						continue;
					}
					if (rows.getBoolean(6)) {
						problems.add(requested + " is memory-optimized, which the run's table lock does not support");
						continue;
					}
					tables.add(new StepTable(rows.getInt(1), rows.getInt(2), rows.getString(3), rows.getString(4),
							qualified.apply(rows.getString(3), rows.getString(4))));
				}
			}
		}
		return tables;
	}

	/**
	 * What would let deleting every row of the tables reach other tables or keep
	 * rows, and the order that deletes children first.
	 */
	static List<StepTable> replacementOrder(Connection connection, List<StepTable> tables, int major,
			List<String> problems) throws SQLException {
		if (tables.isEmpty())
			return List.of();
		String ids = tables.stream().map(t -> String.valueOf(t.id())).collect(Collectors.joining(","));
		String name = "QUOTENAME(OBJECT_SCHEMA_NAME(%1$s))+N'.'+QUOTENAME(OBJECT_NAME(%1$s))";
		String query = "SELECT N'foreign key '+k.name+N' of '+" + name.formatted("k.parent_object_id")
				+ "+N' references '+" + name.formatted("k.referenced_object_id")
				+ "+N', which is not written by the step' FROM sys.foreign_keys k WHERE k.referenced_object_id IN ("
				+ ids + ") AND k.parent_object_id NOT IN (" + ids + ")"
				+ " UNION ALL SELECT N'trigger '+r.name+N' on '+" + name.formatted("r.parent_id")
				+ " FROM sys.triggers r WHERE r.parent_id IN (" + ids + ")"
				+ " UNION ALL SELECT N'security policy '+OBJECT_NAME(p.object_id)+N' on '+"
				+ name.formatted("p.target_object_id") + " FROM sys.security_predicates p WHERE p.target_object_id IN ("
				+ ids + ")" + " UNION ALL SELECT N'system versioning on '+" + name.formatted("t.object_id")
				+ " FROM sys.tables t WHERE t.object_id IN (" + ids + ") AND t.temporal_type=2"
				+ " UNION ALL SELECT N'FileTable '+" + name.formatted("t.object_id")
				+ " FROM sys.tables t WHERE t.object_id IN (" + ids + ") AND t.is_filetable=1"
				+ (major >= 16
						? " UNION ALL SELECT N'ledger table '+" + name.formatted("t.object_id")
								+ " FROM sys.tables t WHERE t.object_id IN (" + ids + ") AND t.ledger_type<>0"
						: "")
				+ " ORDER BY 1";
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(query)) {
			while (rows.next())
				problems.add(rows.getString(1) + "; REPLACE deletes only the written tables, so it is refused");
		}
		// Foreign keys among the written tables: child -> parents.
		Map<Integer, Set<Integer>> parents = new LinkedHashMap<>();
		tables.forEach(t -> parents.put(t.id(), new LinkedHashSet<>()));
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT parent_object_id,referenced_object_id FROM sys.foreign_keys WHERE parent_object_id IN ("
								+ ids + ") AND referenced_object_id IN (" + ids
								+ ") AND parent_object_id<>referenced_object_id")) {
			while (rows.next())
				parents.get(rows.getInt(1)).add(rows.getInt(2));
		}
		// Children first: a table goes once no remaining table references it.
		Map<Integer, StepTable> byId = new LinkedHashMap<>();
		tables.forEach(t -> byId.put(t.id(), t));
		List<StepTable> order = new ArrayList<>();
		Set<Integer> remaining = new LinkedHashSet<>(byId.keySet());
		while (!remaining.isEmpty()) {
			Integer next = remaining.stream()
					.filter(candidate -> remaining.stream()
							.noneMatch(other -> !other.equals(candidate) && parents.get(other).contains(candidate)))
					.findFirst().orElse(null);
			if (next == null) {
				problems.add("the foreign keys among " + remaining.stream().map(id -> byId.get(id).relation()).toList()
						+ " form a cycle, which REPLACE does not support yet");
				break;
			}
			order.add(byId.get(next));
			remaining.remove(next);
		}
		return order;
	}
}
