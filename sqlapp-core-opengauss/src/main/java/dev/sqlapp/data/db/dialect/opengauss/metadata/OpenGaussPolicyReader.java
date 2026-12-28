/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.postgres.PostgresSchemaObject;
import dev.sqlapp.data.db.dialect.postgres.PostgresSchemaObject.Kind;

/**
 * Reads the row-level security policies of a schema from {@code pg_rlspolicy}
 * in one query, as {@code CREATE ROW LEVEL SECURITY POLICY} statements kept
 * with the other PostgreSQL schema objects, so that schema creation and diffs
 * recreate them after the tables.
 * <p>
 * Whether a table enforces row-level security is the table's
 * {@code enable_rowsecurity} and {@code force_rowsecurity} storage options,
 * which the table reader keeps. openGauss policies have no {@code WITH CHECK}
 * expression and no comment.
 * </p>
 */
final class OpenGaussPolicyReader {
	static final String SQL = """
			SELECT n.nspname AS schema_name, p.polname AS name, c.relname AS parent_name,
			 format('CREATE ROW LEVEL SECURITY POLICY %I ON %I.%I', p.polname, n.nspname, c.relname)
			 || CASE WHEN p.polpermissive THEN ' AS PERMISSIVE' ELSE ' AS RESTRICTIVE' END
			 || ' FOR ' || CASE p.polcmd WHEN '*' THEN 'ALL' WHEN 'r' THEN 'SELECT' WHEN 'a' THEN 'INSERT'
			 WHEN 'w' THEN 'UPDATE' WHEN 'd' THEN 'DELETE' END
			 || ' TO ' || COALESCE((SELECT string_agg(CASE WHEN role = 0 THEN 'PUBLIC'
			 ELSE quote_ident(pg_catalog.pg_get_userbyid(role)) END, ', ' ORDER BY role)
			 FROM unnest(p.polroles) role), 'PUBLIC')
			 || CASE WHEN p.polqual IS NULL THEN ''
			 ELSE ' USING (' || pg_catalog.pg_get_expr(p.polqual, p.polrelid) || ')' END AS ddl,
			 format('DROP ROW LEVEL SECURITY POLICY %I ON %I.%I', p.polname, n.nspname, c.relname) AS drop_sql
			FROM pg_catalog.pg_rlspolicy p
			JOIN pg_catalog.pg_class c ON c.oid = p.polrelid
			JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
			WHERE n.nspname = ?
			ORDER BY c.relname, p.polname
			""";

	private OpenGaussPolicyReader() {
	}

	static List<PostgresSchemaObject> read(final Connection connection, final String schema) throws SQLException {
		final var result = new ArrayList<PostgresSchemaObject>();
		try (var statement = connection.prepareStatement(SQL)) {
			statement.setString(1, schema);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					final String ddl = rows.getString("ddl");
					if (ddl == null) {
						throw new SQLException("Cannot read the complete definition of row-level security policy "
								+ rows.getString("name") + " on " + rows.getString("parent_name"));
					}
					result.add(new PostgresSchemaObject(Kind.POLICY, rows.getString("schema_name"),
							rows.getString("name"), rows.getString("parent_name"), List.of(ddl),
							rows.getString("drop_sql"), Map.of()));
				}
			}
		}
		return result;
	}
}
