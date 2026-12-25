/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.model;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.vertica.model.VerticaMigrationModelExecutor.Output;

/**
 * Vertica catalog reads of sqlapp Transform: two queries for every requested
 * relation, so no SELECT is issued per output. Vertica identifiers are
 * case-insensitive, also when quoted, so names are matched in lower case.
 */
final class VerticaModelCatalog {
	/** Features whose write effects sqlapp Transform does not model. */
	static final List<String> FLAGS = List.of("a temporary table", "a flex table", "an external table",
			"immutable rows", "live aggregate projections", "identity or AUTO_INCREMENT columns",
			"SET USING or DEFAULT USING columns", "incoming foreign keys", "access policies");

	/** A relation name in lower case, as Vertica compares names. */
	record Key(String schema, String name) {
		static Key of(String schema, String name) {
			return new Key(schema.toLowerCase(Locale.ROOT), name.toLowerCase(Locale.ROOT));
		}
	}

	private VerticaModelCatalog() {
	}

	/**
	 * Existing relations among the keys, with their unsafe features and primary
	 * keys.
	 */
	static Map<Key, Output> read(Connection connection, List<Key> keys) throws SQLException {
		Map<Key, Output> result = new HashMap<>();
		if (keys.isEmpty())
			return result;
		String among = keys.stream().map(k -> "(LOWER(%1$s) = ? AND LOWER(%2$s) = ?)")
				.collect(Collectors.joining(" OR ", "(", ")"));
		Map<Key, List<String>> primaryKeys = new HashMap<>();
		try (var statement = connection.prepareStatement("""
				SELECT table_schema, table_name, column_name FROM v_catalog.primary_keys
				WHERE %s ORDER BY table_schema, table_name, ordinal_position"""
				.formatted(among.formatted("table_schema", "table_name")))) {
			bind(statement, keys, 1);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					primaryKeys.computeIfAbsent(Key.of(rows.getString(1), rows.getString(2)), k -> new ArrayList<>())
							.add(rows.getString(3));
			}
		}
		String relations = among.formatted("R.S", "R.N");
		try (var statement = connection.prepareStatement("""
				SELECT R.S, R.N, R.K, C.comment,
				  CASE WHEN R.TEMP THEN 1 ELSE 0 END, CASE WHEN R.FLEX THEN 1 ELSE 0 END,
				  CASE WHEN R.EXT <> '' THEN 1 ELSE 0 END, CASE WHEN R.IMMUTABLE IS NULL THEN 0 ELSE 1 END,
				  CASE WHEN R.LAP THEN 1 ELSE 0 END, COALESCE(X.I, 0), COALESCE(X.U, 0), COALESCE(F.F, 0),
				  COALESCE(P.P, 0)
				FROM (
				  SELECT table_schema AS S, table_name AS N, 'T' AS K, table_id AS ID, is_temp_table AS TEMP,
				    is_flextable AS FLEX, COALESCE(table_definition, '') AS EXT,
				    immutable_rows_since_epoch AS IMMUTABLE, has_aggregate_projection AS LAP
				  FROM v_catalog.tables
				  UNION ALL
				  SELECT table_schema, table_name, 'V', table_id, is_local_temp_view, FALSE, '', NULL, FALSE
				  FROM v_catalog.views
				) R
				LEFT JOIN v_catalog.comments C ON C.object_id = R.ID AND C.object_type IN ('TABLE', 'VIEW')
				LEFT JOIN (SELECT table_id, SUM(CASE WHEN is_identity THEN 1 ELSE 0 END) AS I,
				    SUM(CASE WHEN COALESCE(column_set_using, '') <> '' THEN 1 ELSE 0 END) AS U
				  FROM v_catalog.columns WHERE %s GROUP BY table_id) X ON X.table_id = R.ID
				LEFT JOIN (SELECT LOWER(reference_table_schema) AS S, LOWER(reference_table_name) AS N, COUNT(*) AS F
				  FROM v_catalog.foreign_keys GROUP BY 1, 2) F ON F.S = LOWER(R.S) AND F.N = LOWER(R.N)
				LEFT JOIN (SELECT LOWER(table_name) AS T, COUNT(*) AS P FROM v_catalog.access_policy GROUP BY 1) P
				  ON P.T = LOWER(R.S) || '.' || LOWER(R.N)
				WHERE %s""".formatted(among.formatted("table_schema", "table_name"), relations))) {
			bind(statement, keys, 1);
			bind(statement, keys, 1 + keys.size() * 2);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					List<String> unsafe = new ArrayList<>();
					for (int i = 0; i < FLAGS.size(); i++)
						if (rows.getLong(5 + i) != 0)
							unsafe.add(FLAGS.get(i));
					Key key = Key.of(rows.getString(1), rows.getString(2));
					result.put(key,
							new Output(rows.getString(1), rows.getString(2), "V".equals(rows.getString(3)),
									rows.getString(4), List.copyOf(unsafe),
									List.copyOf(primaryKeys.getOrDefault(key, List.of()))));
				}
			}
		}
		return result;
	}

	private static void bind(PreparedStatement statement, List<Key> keys, int first) throws SQLException {
		int index = first;
		for (var key : keys) {
			statement.setString(index++, key.schema());
			statement.setString(index++, key.name());
		}
	}

	/**
	 * Column labels and types of a query, from its prepared metadata, so a changed
	 * view or table is detected before any change.
	 */
	static List<String> shape(Connection connection, String query, boolean nullability) throws SQLException {
		try (var statement = connection.prepareStatement(query)) {
			ResultSetMetaData metadata = statement.getMetaData();
			List<String> result = new ArrayList<>();
			for (int i = 1; i <= metadata.getColumnCount(); i++)
				result.add(metadata.getColumnLabel(i).toLowerCase(Locale.ROOT) + ":" + metadata.getColumnTypeName(i)
						+ "(" + metadata.getPrecision(i) + "," + metadata.getScale(i) + ")"
						+ (nullability
								? metadata.isNullable(i) == ResultSetMetaData.columnNoNulls ? ":NOT NULL" : ":NULL"
								: ""));
			return result;
		}
	}
}
