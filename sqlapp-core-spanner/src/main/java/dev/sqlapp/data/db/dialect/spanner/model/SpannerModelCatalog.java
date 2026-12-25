/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Batched reads of the outputs of a run in the default schema: one query per
 * INFORMATION_SCHEMA view for every requested name, never one per object.
 * Spanner names are case-insensitive, so names are matched in lower case.
 */
final class SpannerModelCatalog {
	/** A column as INFORMATION_SCHEMA.COLUMNS describes it. */
	record StoredColumn(String name, String type, boolean nullable, boolean hidden, boolean generated,
			boolean identity) {
		/** {@code name:TYPE:NULL|NOT NULL}, compared case-insensitively by name. */
		String shape() {
			return name.toLowerCase(Locale.ROOT) + ":" + type.toUpperCase(Locale.ROOT) + ":"
					+ (nullable ? "NULL" : "NOT NULL");
		}
	}

	/** An existing table or view. */
	static final class Output {
		final String name;
		final boolean view;
		String parent, rowDeletionPolicy;
		boolean children, referenced;
		final List<StoredColumn> columns = new ArrayList<>();
		final List<String> primaryKey = new ArrayList<>();
		/** Secondary indexes, and their key plus stored columns in total. */
		int indexes, indexColumns;

		Output(String name, boolean view) {
			this.name = name;
			this.view = view;
		}

		List<StoredColumn> visible() {
			return columns.stream().filter(c -> !c.hidden()).toList();
		}

		List<StoredColumn> hidden() {
			return columns.stream().filter(StoredColumn::hidden).toList();
		}
	}

	private SpannerModelCatalog() {
	}

	static Map<String, Output> read(Connection connection, Collection<String> names) throws SQLException {
		Map<String, Output> result = new LinkedHashMap<>();
		if (names.isEmpty())
			return result;
		Object[] lower = names.stream().map(n -> n.toLowerCase(Locale.ROOT)).distinct().toArray();
		try (var statement = connection.prepareStatement(
				"SELECT t.TABLE_NAME, t.TABLE_TYPE, t.PARENT_TABLE_NAME, t.ROW_DELETION_POLICY_EXPRESSION,"
						+ " EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.TABLES c WHERE c.TABLE_SCHEMA = ''"
						+ " AND c.PARENT_TABLE_NAME = t.TABLE_NAME)"
						+ " FROM INFORMATION_SCHEMA.TABLES t WHERE t.TABLE_SCHEMA = ''"
						+ " AND LOWER(t.TABLE_NAME) IN UNNEST(?)")) {
			statement.setArray(1, connection.createArrayOf("STRING", lower));
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					var output = new Output(rows.getString(1), "VIEW".equals(rows.getString(2)));
					output.parent = rows.getString(3);
					output.rowDeletionPolicy = rows.getString(4);
					output.children = rows.getBoolean(5);
					result.put(output.name.toLowerCase(Locale.ROOT), output);
				}
			}
		}
		if (result.isEmpty())
			return result;
		try (var statement = connection.prepareStatement(
				"SELECT TABLE_NAME, COLUMN_NAME, SPANNER_TYPE, IS_NULLABLE, IS_HIDDEN, IS_GENERATED, IS_IDENTITY"
						+ " FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = '' AND LOWER(TABLE_NAME) IN UNNEST(?)"
						+ " ORDER BY TABLE_NAME, ORDINAL_POSITION")) {
			statement.setArray(1, connection.createArrayOf("STRING", lower));
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					var output = result.get(rows.getString(1).toLowerCase(Locale.ROOT));
					if (output != null)
						output.columns.add(new StoredColumn(rows.getString(2), rows.getString(3),
								"YES".equals(rows.getString(4)), rows.getBoolean(5), "ALWAYS".equals(rows.getString(6)),
								"YES".equals(rows.getString(7))));
				}
			}
		}
		try (var statement = connection.prepareStatement(
				"SELECT TABLE_NAME, INDEX_NAME, INDEX_TYPE, COLUMN_NAME FROM INFORMATION_SCHEMA.INDEX_COLUMNS"
						+ " WHERE TABLE_SCHEMA = '' AND LOWER(TABLE_NAME) IN UNNEST(?)"
						+ " ORDER BY TABLE_NAME, INDEX_NAME, ORDINAL_POSITION")) {
			statement.setArray(1, connection.createArrayOf("STRING", lower));
			try (var rows = statement.executeQuery()) {
				Map<String, java.util.Set<String>> seen = new LinkedHashMap<>();
				while (rows.next()) {
					var output = result.get(rows.getString(1).toLowerCase(Locale.ROOT));
					if (output == null)
						continue;
					if ("PRIMARY_KEY".equals(rows.getString(3)))
						output.primaryKey.add(rows.getString(4));
					else {
						if (seen.computeIfAbsent(output.name, k -> new java.util.HashSet<>()).add(rows.getString(2)))
							output.indexes++;
						output.indexColumns++;
					}
				}
			}
		}
		// Foreign keys of other tables that reference an output.
		try (var statement = connection
				.prepareStatement("SELECT u.TABLE_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS c"
						+ " JOIN INFORMATION_SCHEMA.CONSTRAINT_TABLE_USAGE u ON u.CONSTRAINT_SCHEMA = c.CONSTRAINT_SCHEMA"
						+ " AND u.CONSTRAINT_NAME = c.CONSTRAINT_NAME"
						+ " WHERE c.CONSTRAINT_TYPE = 'FOREIGN KEY' AND u.TABLE_SCHEMA = ''"
						+ " AND LOWER(u.TABLE_NAME) IN UNNEST(?)")) {
			statement.setArray(1, connection.createArrayOf("STRING", lower));
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					var output = result.get(rows.getString(1).toLowerCase(Locale.ROOT));
					if (output != null)
						output.referenced = true;
				}
			}
		}
		return result;
	}
}
