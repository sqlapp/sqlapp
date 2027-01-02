/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseAccessObjects;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;

/** Bulk SHOW GRANTS recovers prefix flags and access-object names missing from older catalogs. */
final class ClickHouseGrantScopes {
	record Scope(String grantee, String database, String table) { }
	record Details(Set<Scope> prefixes, List<ObjectPrivilege> accessObjects) { }
	private record Token(String text, boolean quoted) { }
	private ClickHouseGrantScopes() { }

	static Set<Scope> prefixes(Connection connection, Dialect dialect, List<String> grantees) {
		return read(connection, dialect, grantees).prefixes();
	}

	static Details read(Connection connection, Dialect dialect, List<String> grantees) {
		var names = grantees.stream().distinct().sorted().toList();
		Set<Scope> result = new HashSet<>();
		List<ObjectPrivilege> accessObjects = new ArrayList<>();
		if (names.isEmpty())
			return new Details(result, accessObjects);
		try (var statement = connection.createStatement()) {
			for (int start = 0; start < names.size(); start += 256) {
				var sql = new ClickHouseSqlBuilder(dialect)._add("SHOW GRANTS FOR ").setAppendAutoSpace(false);
				for (int i = start; i < Math.min(start + 256, names.size()); i++) {
					if (i > start)
						sql._add(", ");
					sql.name(names.get(i));
				}
				try (var rows = statement.executeQuery(sql.toString())) {
					while (rows.next()) {
						String definition = rows.getString(1);
						accessObjects.addAll(accessObjects(definition));
						Scope scope = prefix(definition);
						if (scope != null)
							result.add(scope);
					}
				}
			}
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot disambiguate ClickHouse grant scopes; SHOW GRANTS access is required", e);
		}
		return new Details(result, accessObjects);
	}

	static List<ObjectPrivilege> accessObjects(String definition) {
		var tokens = tokens(definition);
		int on = -1, recipient = -1;
		for (int i = 0; i < tokens.size(); i++) {
			if (!tokens.get(i).quoted() && tokens.get(i).text().equals("ON")) on = i;
			if (!tokens.get(i).quoted() && (tokens.get(i).text().equals("TO") || tokens.get(i).text().equals("FROM"))) recipient = i;
		}
		if (on < 0 || recipient < on || recipient + 1 >= tokens.size()) return List.of();
		boolean revoke = tokens.getFirst().text().equals("REVOKE");
		boolean grantOption = definition.startsWith("REVOKE GRANT OPTION FOR ") || definition.endsWith(" WITH GRANT OPTION");
		int start = revoke && grantOption ? 4 : 1;
		var actions = new ArrayList<String>();
		var words = new ArrayList<String>();
		for (int i = start; i <= on; i++) {
			if (i == on || !tokens.get(i).quoted() && tokens.get(i).text().equals(",")) {
				actions.add(String.join(" ", words)); words.clear();
			} else words.add(tokens.get(i).text());
		}
		if (actions.stream().noneMatch(ClickHouseAccessObjects::supports)) return List.of();
		if (actions.stream().anyMatch(action -> !ClickHouseAccessObjects.supports(action)) || recipient != on + 2)
			throw new IllegalArgumentException("Unrecognized ClickHouse access-object grant scope");
		Token target = tokens.get(on + 1);
		if (target.text().isEmpty())
			throw new IllegalArgumentException("Empty ClickHouse access-object identifier");
		var result = new ArrayList<ObjectPrivilege>();
		for (String action : actions) {
			var privilege = new ObjectPrivilege().setHierarchy(false).setPrivilege(action)
					.setGranteeName(ClickHouseAccessDefinitions.principalName(tokens.get(recipient + 1).text()))
					.setState(revoke ? PrivilegeState.Revoke : PrivilegeState.Grant).setGrantable(grantOption);
			ClickHouseAccessObjects.setTarget(privilege, component(target));
			privilege.getSpecifics().put("clickhouse.is_wildcard", "0");
			result.add(privilege);
		}
		return result;
	}

	static Scope prefix(String sql) {
		List<Token> tokens = tokens(sql);
		int on = -1, to = -1;
		for (int i = 0; i < tokens.size(); i++) {
			Token token = tokens.get(i);
			if (!token.quoted() && token.text().equals("ON"))
				on = i;
			if (!token.quoted() && (token.text().equals("TO") || token.text().equals("FROM")))
				to = i;
		}
		if (on < 0 || to <= on || to + 1 >= tokens.size())
			return null; // Membership grants have no ON scope.
		int dot = -1;
		boolean prefix = false;
		for (int i = on + 1; i < to; i++) {
			if (!tokens.get(i).quoted() && tokens.get(i).text().equals("."))
				dot = i;
			if (i > on + 1 && !tokens.get(i).quoted() && tokens.get(i).text().equals("*")
					&& (tokens.get(i - 1).quoted() || !tokens.get(i - 1).text().equals(".")))
				prefix = true;
		}
		if (!prefix)
			return null;
		if (dot < on + 2 || dot + 1 >= to)
			throw new IllegalArgumentException("Unrecognized ClickHouse prefix grant scope");
		return new Scope(tokens.get(to + 1).text(), component(tokens.get(on + 1)), component(tokens.get(dot + 1)));
	}

	private static String component(Token token) {
		return !token.quoted() && token.text().equals("*") ? null : token.text();
	}

	private static List<Token> tokens(String sql) {
		List<Token> result = new ArrayList<>();
		for (int i = 0; i < sql.length();) {
			char c = sql.charAt(i);
			if (Character.isWhitespace(c)) { i++; continue; }
			if (c == '`' || c == '"' || c == '\'') {
				char quote = c;
				StringBuilder value = new StringBuilder();
				boolean closed = false;
				for (i++; i < sql.length(); i++) {
					c = sql.charAt(i);
					if (c == '\\' && i + 1 < sql.length()) {
						char escaped = sql.charAt(++i);
						value.append(switch (escaped) {
							case 'n' -> '\n'; case 'r' -> '\r'; case 't' -> '\t';
							case 'b' -> '\b'; case 'f' -> '\f'; case '0' -> '\0';
							case 'a' -> '\u0007'; case 'v' -> '\u000b';
							case '\\', '`', '"', '\'' -> escaped;
							default -> throw new IllegalArgumentException("Unrecognized ClickHouse SHOW GRANTS escape");
						});
					}
					else if (c == quote) {
						if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) { value.append(quote); i++; }
						else { closed = true; i++; break; }
					} else value.append(c);
				}
				if (!closed)
					throw new IllegalArgumentException("Unterminated ClickHouse SHOW GRANTS token");
				result.add(new Token(value.toString(), true));
			} else if (".*(),;".indexOf(c) >= 0) {
				result.add(new Token(String.valueOf(c), false)); i++;
			} else {
				int start = i++;
				while (i < sql.length() && !Character.isWhitespace(sql.charAt(i)) && ".*(),;".indexOf(sql.charAt(i)) < 0)
					i++;
				result.add(new Token(sql.substring(start, i), false));
			}
		}
		return result;
	}
}
