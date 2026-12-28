/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.model;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Informix catalog reads of sqlapp Transform: two queries for every requested
 * relation, so no SELECT is issued per output.
 */
final class InformixModelCatalog {
	/** Features whose write effects sqlapp Transform does not model. */
	static final List<String> FLAGS = List.of("triggers", "incoming foreign keys", "serial columns",
			"table fragmentation", "a RAW (non-logging) table", "dependent views", "column-level privileges",
			"privileges granted by another user");

	private InformixModelCatalog() {
	}

	/** What the catalog says about an existing relation. */
	record Relation(String name, String owner, String type, int tabId, List<String> unsafe, List<String> primaryKey) {
		boolean view() {
			return "V".equals(type);
		}
	}

	/**
	 * Existing relations among the names, with their unsafe features and primary
	 * keys.
	 */
	static Map<String, Relation> read(Connection connection, List<String> names, String user) throws SQLException {
		String in = String.join(", ", Collections.nCopies(names.size(), "?"));
		Map<String, List<String>> keys = new HashMap<>();
		String parts = IntStream.rangeClosed(1, 16).mapToObj(n -> "ABS(I.PART" + n + ")")
				.collect(Collectors.joining(", "));
		String position = IntStream.rangeClosed(1, 16).mapToObj(n -> "WHEN ABS(I.PART" + n + ") = C.COLNO THEN " + n)
				.collect(Collectors.joining(" "));
		try (var statement = connection.prepareStatement("""
				SELECT TRIM(T.TABNAME), TRIM(C.COLNAME), CASE %s END AS POSITION
				FROM SYSCONSTRAINTS K JOIN SYSTABLES T ON T.TABID = K.TABID
				JOIN SYSINDEXES I ON I.IDXNAME = K.IDXNAME AND I.TABID = K.TABID
				JOIN SYSCOLUMNS C ON C.TABID = K.TABID AND C.COLNO IN (%s)
				WHERE K.CONSTRTYPE = 'P' AND T.TABNAME IN (%s)
				ORDER BY 1, 3""".formatted(position, parts, in))) {
			bind(statement, names, 1);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					keys.computeIfAbsent(rows.getString(1), k -> new ArrayList<>()).add(rows.getString(2));
			}
		}
		Map<String, Relation> result = new HashMap<>();
		try (var statement = connection.prepareStatement("""
				SELECT TRIM(T.TABNAME), TRIM(T.OWNER), T.TABTYPE, T.TABID,
				  (SELECT COUNT(*) FROM SYSTRIGGERS G WHERE G.TABID = T.TABID),
				  (SELECT COUNT(*) FROM SYSREFERENCES R WHERE R.PTABID = T.TABID),
				  (SELECT COUNT(*) FROM SYSCOLUMNS C WHERE C.TABID = T.TABID AND MOD(C.COLTYPE, 256) IN (6, 18, 53)),
				  (SELECT COUNT(*) FROM SYSFRAGMENTS F WHERE F.TABID = T.TABID AND F.FRAGTYPE = 'T'),
				  CASE WHEN BITAND(T.FLAGS, 16) = 16 THEN 1 ELSE 0 END,
				  CASE WHEN T.TABTYPE = 'V' THEN (SELECT COUNT(*) FROM SYSDEPEND D WHERE D.BTABID = T.TABID) ELSE 0 END,
				  CASE WHEN T.TABTYPE = 'V' THEN (SELECT COUNT(*) FROM SYSCOLAUTH A WHERE A.TABID = T.TABID) ELSE 0 END,
				  CASE WHEN T.TABTYPE = 'V' THEN (SELECT COUNT(*) FROM SYSTABAUTH A WHERE A.TABID = T.TABID
				    AND TRIM(A.GRANTOR) <> '' AND TRIM(A.GRANTOR) <> ?) ELSE 0 END
				FROM SYSTABLES T WHERE T.TABNAME IN (%s)""".formatted(in))) {
			statement.setString(1, user);
			bind(statement, names, 2);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					List<String> unsafe = new ArrayList<>();
					for (int i = 0; i < FLAGS.size(); i++)
						if (rows.getLong(5 + i) != 0)
							unsafe.add(FLAGS.get(i));
					String name = rows.getString(1);
					result.put(name, new Relation(name, rows.getString(2), rows.getString(3).strip(), rows.getInt(4),
							List.copyOf(unsafe), List.copyOf(keys.getOrDefault(name, List.of()))));
				}
			}
		}
		return result;
	}

	/**
	 * Ownership rows of the state table for the names: tab id and lineage by
	 * relation.
	 */
	static Map<String, Object[]> state(Connection connection, String table, List<String> names) throws SQLException {
		Map<String, Object[]> result = new HashMap<>();
		try (var statement = connection.prepareStatement(
				"SELECT \"RELATION\", \"TAB_ID\", \"FINGERPRINT\" FROM " + table + " WHERE \"RELATION\" IN ("
						+ String.join(", ", Collections.nCopies(names.size(), "?")) + ")")) {
			bind(statement, names, 1);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					int tabId = rows.getInt(2);
					result.put(rows.getString(1), new Object[] { rows.wasNull() ? null : tabId, rows.getString(3) });
				}
			}
		}
		return result;
	}

	/**
	 * Explicit privileges on a view: grantee, privilege string, without the owner's
	 * own row.
	 */
	static List<String[]> grants(Connection connection, int tabId) throws SQLException {
		List<String[]> result = new ArrayList<>();
		try (var statement = connection.prepareStatement("SELECT TRIM(GRANTOR), TRIM(GRANTEE), TABAUTH FROM"
				+ " SYSTABAUTH WHERE TABID = ? AND TRIM(GRANTOR) <> '' ORDER BY 2, 3")) {
			statement.setInt(1, tabId);
			try (var rows = statement.executeQuery()) {
				while (rows.next())
					result.add(new String[] { rows.getString(1), rows.getString(2), rows.getString(3).strip() });
			}
		}
		return result;
	}

	static int tabId(Connection connection, String name) throws SQLException {
		try (var statement = connection.prepareStatement("SELECT TABID FROM SYSTABLES WHERE TABNAME = ?")) {
			statement.setString(1, name);
			try (var rows = statement.executeQuery()) {
				if (!rows.next())
					throw new SQLException("Informix relation was not found after creating it: " + name);
				return rows.getInt(1);
			}
		}
	}

	private static void bind(PreparedStatement statement, List<String> names, int first) throws SQLException {
		for (int i = 0; i < names.size(); i++)
			statement.setString(first + i, names.get(i));
	}

	/** Column labels, types and nullability of a relation or query. */
	static List<String> shape(Connection connection, String query) throws SQLException {
		try (var statement = connection.prepareStatement(query)) {
			ResultSetMetaData metadata = statement.getMetaData();
			List<String> result = new ArrayList<>();
			for (int i = 1; i <= metadata.getColumnCount(); i++)
				result.add(metadata.getColumnLabel(i) + ":" + metadata.getColumnTypeName(i) + "("
						+ metadata.getPrecision(i) + "," + metadata.getScale(i) + "):"
						+ (metadata.isNullable(i) == ResultSetMetaData.columnNoNulls ? "NOT NULL" : "NULL"));
			return result;
		}
	}
}
