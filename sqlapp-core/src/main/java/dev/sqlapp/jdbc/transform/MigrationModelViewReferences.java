/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.transform;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Finds the views that read a relation from their definitions, for engines
 * whose catalog records no view dependencies. The search never misses a
 * reference by name, but it does not resolve scopes: a column, alias or string
 * with the name of the relation can count as a reference. A result is therefore
 * a view to check or report, not proof of a dependency.
 */
public final class MigrationModelViewReferences {
	/** A relation or other object with its SQL definition. */
	public record Definition(String schema, String name, String sql) {
		public Definition {
			Objects.requireNonNull(name, "name");
		}
	}

	private record Token(String text, boolean name) {
		boolean is(String symbol) {
			return !name && text.equals(symbol);
		}
	}

	private MigrationModelViewReferences() {
	}

	/**
	 * The candidates that read the target directly or through other candidates,
	 * nearest first.
	 *
	 * @param catalog name of the database, which can qualify a relation too, or
	 *                null
	 * @param key     folds an identifier as the engine compares it
	 */
	public static List<Definition> dependents(Definition target, Collection<Definition> candidates, String catalog,
			UnaryOperator<String> key) {
		var remaining = new ArrayList<>(candidates);
		remaining.remove(target);
		var result = new ArrayList<Definition>();
		var queue = new ArrayDeque<Definition>(List.of(target));
		while (!queue.isEmpty()) {
			var relation = queue.remove();
			for (var iterator = remaining.iterator(); iterator.hasNext();) {
				var candidate = iterator.next();
				if (mentions(candidate.sql(), relation, catalog, key)) {
					iterator.remove();
					result.add(candidate);
					queue.add(candidate);
				}
			}
		}
		return result;
	}

	/** Whether the SQL can refer to the relation. */
	public static boolean mentions(String sql, Definition relation, String catalog, UnaryOperator<String> key) {
		if (sql == null)
			return false;
		String wanted = key.apply(relation.name());
		Set<String> qualifiers = new java.util.HashSet<>();
		if (relation.schema() != null)
			qualifiers.add(key.apply(relation.schema()));
		if (catalog != null)
			qualifiers.add(key.apply(catalog));
		var tokens = tokens(sql);
		for (int i = 0; i < tokens.size(); i++) {
			var token = tokens.get(i);
			if (!token.name() || !key.apply(token.text()).equals(wanted))
				continue;
			// "name." qualifies a column of a relation that FROM names on its own.
			if (i + 1 < tokens.size() && tokens.get(i + 1).is("."))
				continue;
			// "other.name" is a column, or a relation of another schema.
			if (i > 1 && tokens.get(i - 1).is(".") && tokens.get(i - 2).name()
					&& !qualifiers.contains(key.apply(tokens.get(i - 2).text())))
				continue;
			return true;
		}
		return false;
	}

	/**
	 * Words and quoted text as names, other characters as symbols; comments are
	 * dropped. Text in brackets is a name and is also read token by token, since it
	 * is an identifier in some engines and an expression in others.
	 */
	private static List<Token> tokens(String sql) {
		var result = new ArrayList<Token>();
		int i = 0;
		while (i < sql.length()) {
			char c = sql.charAt(i);
			if (Character.isWhitespace(c)) {
				i++;
			} else if (sql.startsWith("--", i)) {
				int end = sql.indexOf('\n', i);
				i = end < 0 ? sql.length() : end + 1;
			} else if (sql.startsWith("/*", i)) {
				int end = sql.indexOf("*/", i + 2);
				i = end < 0 ? sql.length() : end + 2;
			} else if (c == '"' || c == '`' || c == '\'') {
				var text = new StringBuilder();
				for (i++; i < sql.length(); i++) {
					if (sql.charAt(i) == c) {
						if (i + 1 < sql.length() && sql.charAt(i + 1) == c)
							i++;
						else
							break;
					}
					text.append(sql.charAt(i));
				}
				i++;
				result.add(new Token(text.toString(), true));
			} else if (Character.isLetterOrDigit(c) || c == '_' || c == '$' || c > 127) {
				int start = i;
				while (i < sql.length() && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_'
						|| sql.charAt(i) == '$' || sql.charAt(i) > 127))
					i++;
				result.add(new Token(sql.substring(start, i), true));
			} else {
				if (c == '[') {
					int end = sql.indexOf(']', i);
					if (end > 0)
						result.add(new Token(sql.substring(i + 1, end), true));
				} else if (c != ']') {
					result.add(new Token(String.valueOf(c), false));
				}
				i++;
			}
		}
		return result;
	}
}
