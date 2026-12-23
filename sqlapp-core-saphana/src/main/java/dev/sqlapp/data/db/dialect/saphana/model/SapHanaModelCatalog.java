/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.model;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * SAP HANA catalog reads of sqlapp Transform: one query for every requested
 * relation, so no SELECT is issued per output.
 */
final class SapHanaModelCatalog {
	/**
	 * Flags read for each relation, in column order after the five leading columns.
	 */
	private static final List<String> FLAGS = List.of("a temporary table", "an unsupported table or view type",
			"system-versioning or application-time periods", "a structured privilege check", "masked columns",
			"series data", "schema flexibility", "record commit timestamps", "replication", "insert-only rows",
			"an invalid definition", "parameters", "anonymization", "a result cache", "a check option",
			"a read-only definition", "incoming foreign keys", "triggers", "generated, identity or hidden columns");

	private SapHanaModelCatalog() {
	}

	/** OR of (schema = ? AND name = ?) pairs. */
	static String where(int count, String schema, String name) {
		return IntStream.range(0, count).mapToObj(i -> "(" + schema + " = ? AND " + name + " = ?)")
				.collect(Collectors.joining(" OR "));
	}

	/**
	 * Relations among the names, tables first then views, with their kind, store,
	 * comment and unsafe-feature flags. Binds the schema and name pairs twice.
	 */
	static String outputsSql(int count) {
		String triggers = "(SELECT COUNT(*) FROM TRIGGERS G WHERE G.SUBJECT_TABLE_SCHEMA = %1$s.SCHEMA_NAME"
				+ " AND G.SUBJECT_TABLE_NAME = %1$s.%2$s AND G.TRIGGER_NAME NOT LIKE '\\_SYS\\_TRIGGER%%' ESCAPE '\\')";
		return """
				SELECT T.SCHEMA_NAME, T.TABLE_NAME, 'T', T.TABLE_TYPE, T.COMMENTS,
				  CASE WHEN T.IS_TEMPORARY = 'TRUE' THEN 1 ELSE 0 END,
				  CASE WHEN T.TABLE_TYPE IN ('ROW', 'COLUMN') THEN 0 ELSE 1 END,
				  CASE WHEN T.TEMPORAL_TYPE IS NULL THEN 0 ELSE 1 END,
				  CASE WHEN T.HAS_STRUCTURED_PRIVILEGE_CHECK = 'TRUE' THEN 1 ELSE 0 END,
				  CASE WHEN T.HAS_MASKED_COLUMNS = 'TRUE' THEN 1 ELSE 0 END,
				  CASE WHEN T.IS_SERIES_TABLE = 'TRUE' THEN 1 ELSE 0 END,
				  CASE WHEN T.HAS_SCHEMA_FLEXIBILITY = 'TRUE' THEN 1 ELSE 0 END,
				  CASE WHEN T.HAS_RECORD_COMMIT_TIMESTAMP = 'TRUE' THEN 1 ELSE 0 END,
				  CASE WHEN T.IS_REPLICA = 'TRUE' OR T.IS_REPLICATION_LOG_ENABLED = 'TRUE' THEN 1 ELSE 0 END,
				  CASE WHEN T.IS_INSERT_ONLY = 'TRUE' THEN 1 ELSE 0 END,
				  0, 0, 0, 0, 0, 0,
				  (SELECT COUNT(*) FROM REFERENTIAL_CONSTRAINTS R
				    WHERE R.REFERENCED_SCHEMA_NAME = T.SCHEMA_NAME AND R.REFERENCED_TABLE_NAME = T.TABLE_NAME),
				  %s,
				  (SELECT COUNT(*) FROM TABLE_COLUMNS C WHERE C.SCHEMA_NAME = T.SCHEMA_NAME AND C.TABLE_NAME = T.TABLE_NAME
				    AND (C.GENERATION_TYPE IS NOT NULL OR C.GENERATED_ALWAYS_AS IS NOT NULL OR C.IS_HIDDEN = 'TRUE'))
				FROM TABLES T WHERE %s
				UNION ALL
				SELECT V.SCHEMA_NAME, V.VIEW_NAME, 'V', V.VIEW_TYPE, V.COMMENTS,
				  0,
				  CASE WHEN V.VIEW_TYPE = 'ROW' AND V.IS_COLUMN_VIEW = 'FALSE' THEN 0 ELSE 1 END,
				  0,
				  CASE WHEN V.HAS_STRUCTURED_PRIVILEGE_CHECK = 'TRUE' THEN 1 ELSE 0 END,
				  CASE WHEN V.HAS_MASKED_COLUMNS = 'TRUE' THEN 1 ELSE 0 END,
				  0, 0, 0, 0, 0,
				  CASE WHEN V.IS_VALID = 'TRUE' THEN 0 ELSE 1 END,
				  CASE WHEN V.HAS_PARAMETERS = 'TRUE' THEN 1 ELSE 0 END,
				  CASE WHEN V.HAS_ANONYMIZATION = 'TRUE' THEN 1 ELSE 0 END,
				  CASE WHEN V.HAS_CACHE = 'NONE' THEN 0 ELSE 1 END,
				  CASE WHEN V.HAS_CHECK_OPTION = 'TRUE' THEN 1 ELSE 0 END,
				  CASE WHEN V.IS_READ_ONLY = 'TRUE' THEN 1 ELSE 0 END,
				  0,
				  %s,
				  0
				FROM VIEWS V WHERE %s
				"""
				.formatted(triggers.formatted("T", "TABLE_NAME"), where(count, "T.SCHEMA_NAME", "T.TABLE_NAME"),
						triggers.formatted("V", "VIEW_NAME"), where(count, "V.SCHEMA_NAME", "V.VIEW_NAME"));
	}

	/** The unsafe features of the current row of {@link #outputsSql}. */
	static List<String> unsafe(ResultSet rows) throws SQLException {
		List<String> result = new ArrayList<>();
		for (int i = 0; i < FLAGS.size(); i++)
			if (rows.getLong(6 + i) != 0)
				result.add(FLAGS.get(i));
		return List.copyOf(result);
	}

	/**
	 * Column names, types and nullability of a relation, from its result metadata.
	 */
	static List<String> shape(Connection connection, String relation) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT * FROM " + relation + " WHERE 1=0")) {
			var metadata = rows.getMetaData();
			List<String> result = new ArrayList<>();
			for (int i = 1; i <= metadata.getColumnCount(); i++)
				result.add(metadata.getColumnName(i) + ":" + metadata.getColumnTypeName(i) + "("
						+ metadata.getPrecision(i) + "," + metadata.getScale(i) + "):"
						+ (metadata.isNullable(i) == java.sql.ResultSetMetaData.columnNoNulls ? "NOT NULL" : "NULL"));
			return result;
		}
	}
}
