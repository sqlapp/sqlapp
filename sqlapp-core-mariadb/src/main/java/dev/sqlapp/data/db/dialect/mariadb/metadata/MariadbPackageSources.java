/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import java.sql.*;
import java.util.Locale;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlDefiner;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlStoredObjectContext;
import dev.sqlapp.data.schemas.AbstractSchemaObject;

/** Reconstructs executable native CREATE DDL from bulk catalog fields, including old empty body_utf8 rows. */
final class MariadbPackageSources {
	private MariadbPackageSources() { }

	static String query(Connection connection, String kind, boolean source) {
		StringBuilder converted = new StringBuilder(source ? "CASE p.character_set_client "
				+ "WHEN 'utf8' THEN CONVERT(p.body USING utf8mb4) WHEN 'utf8mb3' THEN CONVERT(p.body USING utf8mb4) WHEN 'utf8mb4' THEN CONVERT(p.body USING utf8mb4) " : "NULL");
		if (source) {
			try (Statement statement = connection.createStatement();
					ResultSet rows = statement.executeQuery("SELECT CHARACTER_SET_NAME FROM information_schema.CHARACTER_SETS ORDER BY CHARACTER_SET_NAME")) {
				while (rows.next()) {
					String charset = rows.getString(1);
					if (!charset.matches("[a-zA-Z0-9_]+")) throw new SQLException("Invalid catalog charset: " + charset);
					if(java.util.Set.of("utf8","utf8mb3","utf8mb4").contains(charset.toLowerCase(Locale.ROOT))) continue;
					converted.append("WHEN '").append(charset).append("' THEN CONVERT(CONVERT(p.body USING ")
							.append(charset).append(") USING utf8mb4) ");
				}
			} catch (SQLException failure) { throw new IllegalStateException("Cannot read MariaDB package charsets", failure); }
			converted.append("ELSE NULL END");
		}
		return "SELECT p.db, p.name, p.type, p.definer, p.security_type, p.comment, p.sql_mode, "
				+ "p.character_set_client, p.collation_connection, p.db_collation, p.created, p.modified, "
				+ converted + " AS source FROM mysql.proc p WHERE p.type='" + kind + "' "
				+ "/*if isNotEmpty(schemaName)*/ AND p.db IN /*schemaName*/('test') /*end*/ "
				+ "/*if isNotEmpty(packageName)*/ AND p.name IN /*packageName*/('p') /*end*/ "
				+ "ORDER BY p.db, p.name";
	}

	static void read(ResultSet rows, AbstractSchemaObject<?> object, String kind, boolean source) throws SQLException {
		object.setCatalogName("def");
		object.setSchemaName(rows.getString("db"));
		object.setRemarks(rows.getString("comment"));
		Timestamp created = rows.getTimestamp("created"), modified = rows.getTimestamp("modified");
		if (created != null) object.setCreatedAt(created.toLocalDateTime());
		if (modified != null) object.setLastAlteredAt(modified.toLocalDateTime());
		MySqlStoredObjectContext.read(rows, object);
		if("".equals(rows.getString("sql_mode"))) object.getSpecifics().put("mariadb_sql_mode_empty","true");
		object.getSpecifics().put("mariadb_db_collation", rows.getString("db_collation"));
		MySqlDefiner.read(object.getSpecifics(), rows.getString("definer"));
		if (!source) return;
		String text = rows.getString("source");
		if (text == null || text.isBlank()) throw new SQLException("Missing MariaDB package source/charset: " + object.getName());
		String raw = rows.getString("definer");
		if (raw == null || raw.indexOf('@') < 0 || raw.indexOf('@') != raw.lastIndexOf('@'))
			throw new SQLException("Ambiguous MariaDB package definer; cannot reconstruct it safely: " + object.getName());
		int separator = raw.indexOf('@');
		String definer = MySqlAccount.sql(MySqlAccount.name(raw.substring(0,separator),raw.substring(separator+1)));
		String security = rows.getString("security_type");
		if (!"DEFINER".equals(security) && !"INVOKER".equals(security)) throw new SQLException("Invalid package security type");
		String comment = object.getRemarks();
		String mode = rows.getString("sql_mode");
		String header = "CREATE DEFINER = " + definer + " " + kind + " " + quote(object.getSchemaName()) + "." + quote(object.getName())
				+ " SQL SECURITY " + security;
		if (comment != null && !comment.isEmpty()) header += " COMMENT " + literal(comment, mode);
		object.setDefinition(header + "\n" + text);
	}

	static String quote(String value) { return "`" + value.replace("`","``") + "`"; }
	static String literal(String value, String mode) {
		if (mode == null || !java.util.Arrays.asList(mode.toUpperCase(Locale.ROOT).split(",")).contains("NO_BACKSLASH_ESCAPES"))
			value = value.replace("\\", "\\\\");
		return "'" + value.replace("'", "''") + "'";
	}
}
