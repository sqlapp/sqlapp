/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.model;

import java.sql.Connection;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.firebird.model.FirebirdMigrationModelExecutor.Output;

/**
 * Firebird catalog reads of sqlapp Transform: two queries for every requested
 * relation, so no SELECT is issued per output.
 */
final class FirebirdModelCatalog {
	private static final List<String> FLAGS = List.of("triggers", "incoming foreign keys",
			"computed or identity columns", "an external file");

	private FirebirdModelCatalog() {
	}

	/**
	 * Existing relations among the names, with their unsafe features and primary
	 * keys.
	 */
	static List<Output> read(Connection connection, List<String> names) throws SQLException {
		String in = String.join(", ", Collections.nCopies(names.size(), "?"));
		Map<String, List<String>> keys = new HashMap<>();
		try (var statement = connection.prepareStatement("""
				SELECT TRIM(K.RDB$RELATION_NAME), TRIM(S.RDB$FIELD_NAME) FROM RDB$RELATION_CONSTRAINTS K
				JOIN RDB$INDEX_SEGMENTS S ON S.RDB$INDEX_NAME = K.RDB$INDEX_NAME
				WHERE K.RDB$CONSTRAINT_TYPE = 'PRIMARY KEY' AND K.RDB$RELATION_NAME IN (%s)
				ORDER BY K.RDB$RELATION_NAME, S.RDB$FIELD_POSITION""".formatted(in))) {
			bind(statement, names);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					keys.computeIfAbsent(rows.getString(1), k -> new ArrayList<>()).add(rows.getString(2));
			}
		}
		List<Output> result = new ArrayList<>();
		// RDB$SYSTEM_FLAG 0 marks user triggers; CHECK constraints add system ones.
		try (var statement = connection.prepareStatement("""
				SELECT TRIM(R.RDB$RELATION_NAME), COALESCE(R.RDB$RELATION_TYPE, 0), R.RDB$DESCRIPTION,
				  (SELECT COUNT(*) FROM RDB$TRIGGERS G WHERE G.RDB$RELATION_NAME = R.RDB$RELATION_NAME
				    AND COALESCE(G.RDB$SYSTEM_FLAG, 0) = 0),
				  (SELECT COUNT(*) FROM RDB$REF_CONSTRAINTS F
				    JOIN RDB$RELATION_CONSTRAINTS U ON U.RDB$CONSTRAINT_NAME = F.RDB$CONST_NAME_UQ
				    WHERE U.RDB$RELATION_NAME = R.RDB$RELATION_NAME),
				  (SELECT COUNT(*) FROM RDB$RELATION_FIELDS C JOIN RDB$FIELDS D ON D.RDB$FIELD_NAME = C.RDB$FIELD_SOURCE
				    WHERE C.RDB$RELATION_NAME = R.RDB$RELATION_NAME AND R.RDB$VIEW_BLR IS NULL
				    AND (D.RDB$COMPUTED_BLR IS NOT NULL OR C.RDB$IDENTITY_TYPE IS NOT NULL)),
				  CASE WHEN R.RDB$EXTERNAL_FILE IS NULL THEN 0 ELSE 1 END
				FROM RDB$RELATIONS R WHERE R.RDB$RELATION_NAME IN (%s)""".formatted(in))) {
			bind(statement, names);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					List<String> unsafe = new ArrayList<>();
					for (int i = 0; i < FLAGS.size(); i++)
						if (rows.getLong(4 + i) != 0)
							unsafe.add(FLAGS.get(i));
					String name = rows.getString(1);
					result.add(new Output(name, rows.getInt(2), rows.getString(3), List.copyOf(unsafe),
							List.copyOf(keys.getOrDefault(name, List.of()))));
				}
			}
		}
		return result;
	}

	private static void bind(java.sql.PreparedStatement statement, List<String> names) throws SQLException {
		for (int i = 0; i < names.size(); i++)
			statement.setString(i + 1, names.get(i));
	}

	/**
	 * Column labels and types of a query, from its prepared metadata, so a changed
	 * view is detected before any DDL.
	 */
	static List<String> shape(Connection connection, String query, boolean nullability) throws SQLException {
		try (var statement = connection.prepareStatement(query)) {
			ResultSetMetaData metadata = statement.getMetaData();
			List<String> result = new ArrayList<>();
			for (int i = 1; i <= metadata.getColumnCount(); i++)
				result.add(metadata.getColumnLabel(i) + ":" + metadata.getColumnTypeName(i) + "("
						+ metadata.getPrecision(i) + "," + metadata.getScale(i) + ")"
						+ (nullability
								? metadata.isNullable(i) == ResultSetMetaData.columnNoNulls ? ":NOT NULL" : ":NULL"
								: ""));
			return result;
		}
	}
}
