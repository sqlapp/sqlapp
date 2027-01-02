/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.schemas.Role;

/** Bulk SHOW CREATE retains settings and profile references without N+1 queries. */
final class ClickHouseAccessDefinitions {
	private ClickHouseAccessDefinitions() { }

	static String principalName(String name) {
		if (name == null || name.isBlank() || !name.equals(name.trim()))
			throw new IllegalArgumentException("ClickHouse access principal has a blank or edge-whitespace name "
					+ "that the shared Schema model cannot preserve; use explicit native access SQL");
		return name;
	}

	static void loadRoles(Connection connection, Dialect dialect, List<Role> roles) {
		if (roles.isEmpty())
			return;
		Map<String, Role> remaining = new HashMap<>();
		for (Role role : roles)
			remaining.put(role.getName(), role);
		try (var statement = connection.createStatement()) {
			// Bound statement length while retaining set-based metadata retrieval.
			for (int start = 0; start < roles.size(); start += 256) {
				var sql = new ClickHouseSqlBuilder(dialect)._add("SHOW CREATE ROLE ").setAppendAutoSpace(false);
				for (int i = start; i < Math.min(start + 256, roles.size()); i++) {
					if (i > start)
						sql._add(", ");
					sql.name(roles.get(i).getName());
				}
				try (var rows = statement.executeQuery(sql.toString())) {
					while (rows.next()) {
						String definition = rows.getString(1);
						Role role = remaining.remove(roleName(definition));
						if (role == null)
							throw new SQLException("Unexpected or duplicate ClickHouse role definition");
						role.setDefinition(definition);
					}
				}
			}
			if (!remaining.isEmpty())
				throw new SQLException("Missing ClickHouse role definitions: " + remaining.keySet());
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read ClickHouse role definitions; SHOW ROLES is required", e);
		}
	}

	static String roleName(String definition) {
		String prefix = "CREATE ROLE ";
		if (definition == null || !definition.startsWith(prefix))
			throw new IllegalArgumentException("Expected canonical CREATE ROLE definition");
		int start = prefix.length();
		if (start >= definition.length())
			throw new IllegalArgumentException("Missing ClickHouse role name");
		char quote = definition.charAt(start);
		if (quote != '`' && quote != '"') {
			int end = start;
			while (end < definition.length() && !Character.isWhitespace(definition.charAt(end)))
				end++;
			return definition.substring(start, end);
		}
		StringBuilder name = new StringBuilder();
		for (int i = start + 1; i < definition.length(); i++) {
			char c = definition.charAt(i);
			if (c == '\\' && i + 1 < definition.length())
				name.append(definition.charAt(++i));
			else if (c == quote) {
				if (i + 1 < definition.length() && definition.charAt(i + 1) == quote) {
					name.append(quote);
					i++;
				} else
					return name.toString();
			} else
				name.append(c);
		}
		throw new IllegalArgumentException("Unterminated ClickHouse role identifier");
	}
}
