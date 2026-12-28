/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Bulk preflight of persistent outputs; private stages use SHOW metadata. */
final class MySqlModelCatalog {
	record Name(String database, String table) {
		Name normalized(boolean fold) {
			return fold ? new Name(database.toLowerCase(Locale.ROOT), table.toLowerCase(Locale.ROOT)) : this;
		}
	}

	record ColumnInfo(String name, String type, String collation, boolean nullable) {
		ColumnInfo {
			name = name.toLowerCase(Locale.ROOT);
			type = type.toLowerCase(Locale.ROOT).replaceAll("^(tinyint|smallint|mediumint|int|bigint)\\(\\d+\\)", "$1");
		}
	}

	static final class Output {
		final String type, comment, definition;
		final List<ColumnInfo> columns = new ArrayList<>();
		final List<String> primaryKey = new ArrayList<>();
		boolean unsafe;
		boolean rebuildUnsafe;

		Output(String type, String comment, String definition) {
			this.type = type;
			this.comment = comment;
			this.definition = definition;
		}
	}

	private MySqlModelCatalog() {
	}

	static Map<Name, Output> read(Connection connection, List<Name> names, boolean fold, String columnDefaultExpression,
			Set<String> viewSecurityTypes, Set<String> viewCheckOptions,
			java.util.function.Predicate<String> canDescribeView) throws SQLException {
		Map<Name, Output> result = new LinkedHashMap<>();
		query(connection,
				"SELECT t.TABLE_SCHEMA,t.TABLE_NAME,t.TABLE_TYPE,t.TABLE_COMMENT,t.ENGINE,v.VIEW_DEFINITION,v.SECURITY_TYPE,v.CHECK_OPTION "
						+ "FROM INFORMATION_SCHEMA.TABLES t LEFT JOIN INFORMATION_SCHEMA.VIEWS v ON t.TABLE_SCHEMA=v.TABLE_SCHEMA AND t.TABLE_NAME=v.TABLE_NAME WHERE "
						+ condition(names, "t.TABLE_SCHEMA", "t.TABLE_NAME", fold),
				names, rows -> {
					var output = new Output(rows.getString(3), rows.getString(4), rows.getString(6));
					boolean engineUnsafe = "BASE TABLE".equals(output.type)
							&& !"InnoDB".equalsIgnoreCase(rows.getString(5));
					boolean viewUnsafe = "VIEW".equals(output.type) && (rows.getString(7) == null
							|| !viewSecurityTypes.contains(rows.getString(7)) || rows.getString(8) == null
							|| !viewCheckOptions.contains(rows.getString(8)));
					output.unsafe = engineUnsafe || viewUnsafe;
					output.rebuildUnsafe = engineUnsafe || viewUnsafe;
					result.put(new Name(rows.getString(1), rows.getString(2)).normalized(fold), output);
				});
		names = names.stream().filter(name -> {
			Output output = result.get(name.normalized(fold));
			if (output != null && "VIEW".equals(output.type) && !canDescribeView.test(output.definition)) {
				output.unsafe = true;
				output.rebuildUnsafe = true;
				return false;
			}
			return true;
		}).toList();
		if (names.isEmpty())
			return result;
		query(connection, "SELECT TABLE_SCHEMA,TABLE_NAME,COLUMN_NAME,COLUMN_TYPE,COLLATION_NAME,IS_NULLABLE,"
				+ columnDefaultExpression + ",EXTRA,GENERATION_EXPRESSION " + "FROM INFORMATION_SCHEMA.COLUMNS WHERE "
				+ condition(names, "TABLE_SCHEMA", "TABLE_NAME", fold)
				+ " ORDER BY TABLE_SCHEMA,TABLE_NAME,ORDINAL_POSITION", names, rows -> {
					Output output = result.get(new Name(rows.getString(1), rows.getString(2)).normalized(fold));
					if (output != null) {
						output.columns.add(new ColumnInfo(rows.getString(3), rows.getString(4), rows.getString(5),
								"YES".equals(rows.getString(6))));
						String extra = rows.getString(8), expression = rows.getString(9);
						if ("BASE TABLE".equals(output.type)) {
							boolean colUnsafe = rows.getString(7) != null || extra != null && !extra.isEmpty()
									|| expression != null && !expression.isEmpty();
							output.unsafe |= colUnsafe;
							output.rebuildUnsafe |= colUnsafe;
						}
					}
				});
		query(connection,
				"SELECT c.TABLE_SCHEMA,c.TABLE_NAME,c.CONSTRAINT_TYPE FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS c WHERE "
						+ condition(names, "c.TABLE_SCHEMA", "c.TABLE_NAME", fold)
						+ " ORDER BY c.TABLE_SCHEMA,c.TABLE_NAME",
				names, rows -> {
					Output output = result.get(new Name(rows.getString(1), rows.getString(2)).normalized(fold));
					if (output != null) {
						String type = rows.getString(3);
						if (!"PRIMARY KEY".equals(type)) {
							output.unsafe = true;
							if ("FOREIGN KEY".equals(type))
								output.rebuildUnsafe = true;
						}
					}
				});
		query(connection,
				"SELECT TABLE_SCHEMA,TABLE_NAME,INDEX_NAME,COLUMN_NAME FROM INFORMATION_SCHEMA.STATISTICS WHERE ("
						+ condition(names, "TABLE_SCHEMA", "TABLE_NAME", fold)
						+ ") ORDER BY TABLE_SCHEMA,TABLE_NAME,INDEX_NAME,SEQ_IN_INDEX",
				names, rows -> {
					Output output = result.get(new Name(rows.getString(1), rows.getString(2)).normalized(fold));
					if (output != null) {
						if ("PRIMARY".equals(rows.getString(3)) && rows.getString(4) != null)
							output.primaryKey.add(rows.getString(4).toLowerCase(Locale.ROOT));
						else
							output.unsafe = true;
					}
				});
		unsafe(connection, "SELECT EVENT_OBJECT_SCHEMA,EVENT_OBJECT_TABLE FROM INFORMATION_SCHEMA.TRIGGERS WHERE "
				+ condition(names, "EVENT_OBJECT_SCHEMA", "EVENT_OBJECT_TABLE", fold), names, result, fold);
		unsafe(connection,
				"SELECT REFERENCED_TABLE_SCHEMA,REFERENCED_TABLE_NAME FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE WHERE "
						+ condition(names, "REFERENCED_TABLE_SCHEMA", "REFERENCED_TABLE_NAME", fold),
				names, result, fold);
		unsafe(connection,
				"SELECT TABLE_SCHEMA,TABLE_NAME FROM INFORMATION_SCHEMA.PARTITIONS WHERE PARTITION_NAME IS NOT NULL AND ("
						+ condition(names, "TABLE_SCHEMA", "TABLE_NAME", fold) + ")",
				names, result, fold);
		return result;
	}

	private static void unsafe(Connection connection, String sql, List<Name> names, Map<Name, Output> outputs,
			boolean fold) throws SQLException {
		query(connection, sql, names, rows -> {
			Output output = outputs.get(new Name(rows.getString(1), rows.getString(2)).normalized(fold));
			if (output != null) {
				output.unsafe = true;
				output.rebuildUnsafe = true;
			}
		});
	}

	private static String condition(List<Name> names, String database, String table, boolean fold) {
		if (fold) {
			database = "LOWER(" + database + ")";
			table = "LOWER(" + table + ")";
		}
		return String.join(" OR ",
				java.util.Collections.nCopies(names.size(), "(" + database + "=? AND " + table + "=?)"));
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
