/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Finds the names in the table positions of masked SQL text: after {@code FROM},
 * {@code JOIN}, {@code INTO}, {@code UPDATE} and similar words. It does not parse
 * the whole grammar. Names of common table expressions, functions and parameters
 * are left out; a name can still be a view, a synonym or a temporary table, so
 * callers look every name up in a schema.
 */
public final class SqlTableNames {

	private enum Kind {
		WORD, QUOTED, SYMBOL
	}

	private record Token(Kind kind, String text, String upper) {
		boolean is(String... values) {
			if (kind == Kind.QUOTED) {
				return false;
			}
			for (String value : values) {
				if (value.equals(upper)) {
					return true;
				}
			}
			return false;
		}
	}

	private static final Token END = new Token(Kind.SYMBOL, "", "");

	/** Words that follow a table name and are not its alias. */
	private static final Set<String> NOT_ALIAS = Set.of("ON", "USING", "WHERE", "SET", "JOIN", "INNER", "LEFT", "RIGHT",
			"FULL", "CROSS", "OUTER", "NATURAL", "GROUP", "ORDER", "HAVING", "UNION", "EXCEPT", "INTERSECT", "MINUS",
			"LIMIT", "OFFSET", "FETCH", "FOR", "WINDOW", "WITH", "VALUES", "SELECT", "WHEN", "START", "CONNECT", "USE",
			"FORCE", "IGNORE", "PARTITION", "SUBPARTITION", "SAMPLE", "TABLESAMPLE", "PIVOT", "UNPIVOT", "RETURNING",
			"OUTPUT", "OPTION", "STRAIGHT_JOIN", "DEFAULT", "LATERAL", "MODEL", "QUALIFY", "FROM");

	/** Words that end the table list of a query, so that a comma has another meaning. */
	private static final Set<String> END_OF_TABLES = Set.of("WHERE", "GROUP", "ORDER", "HAVING", "SET", "UNION", "EXCEPT",
			"INTERSECT", "MINUS", "LIMIT", "OFFSET", "FETCH", "FOR", "WINDOW", "VALUES", "WHEN", "START", "CONNECT",
			"RETURNING", "OUTPUT", "OPTION", "MODEL", "QUALIFY", "SELECT");

	/** State of one level of parentheses. */
	private static final class Level {
		/** A query or DML statement began here, so that FROM is not part of a function. */
		boolean statement;
		boolean insert;
		boolean tables;
		boolean expectTable;
		/** Name of the common table expression whose body this is. */
		String cte;
		boolean cteRepeated;
	}

	private final List<Token> tokens;
	private final Set<List<String>> names = new LinkedHashSet<>();
	private final Set<String> aliases = new HashSet<>();
	private final Set<String> ctes = new HashSet<>();
	/** Targets such as {@code o} in {@code DELETE o FROM orders o}. */
	private final Set<List<String>> targets = new LinkedHashSet<>();
	private final Deque<Level> levels = new ArrayDeque<>();

	private SqlTableNames(List<Token> tokens) {
		this.tokens = tokens;
	}

	/**
	 * Finds table names.
	 *
	 * @param maskedText text from {@link SqlLiteralMasker}, without comments
	 * @return the parts of each name, for example schema and table, without quotes and
	 *         in the order of appearance. A part left out in the text is empty
	 */
	public static List<List<String>> find(String maskedText) {
		return new SqlTableNames(tokenize(maskedText)).find();
	}

	/**
	 * Splits a qualified name such as {@code [shop].[dbo].[orders]} into its parts,
	 * without quotes. A part left out is empty.
	 */
	static List<String> parts(String qualifiedName) {
		Set<List<String>> into = new LinkedHashSet<>();
		new SqlTableNames(tokenize(qualifiedName)).table(0, true, into);
		return into.isEmpty() ? List.of(qualifiedName) : into.iterator().next();
	}

	private List<List<String>> find() {
		levels.push(new Level());
		for (int i = 0; i < tokens.size();) {
			i = next(i);
		}
		for (List<String> target : targets) {
			if (target.size() > 1 || !aliases.contains(key(target.getFirst()))) {
				names.add(target);
			}
		}
		return List.copyOf(names);
	}

	private int next(int i) {
		Token token = token(i);
		Level level = levels.peek();
		if (level.expectTable) {
			if (token.is("ONLY", "LATERAL")) {
				return i + 1;
			}
			level.expectTable = false;
			if (token.is("(")) {
				// A joined table or a subquery
				Level inner = new Level();
				inner.statement = true;
				inner.tables = true;
				inner.expectTable = true;
				levels.push(inner);
				return i + 1;
			}
			if (isName(token) && !token.is("SELECT", "WITH", "VALUES")) {
				return table(i, level.insert, names);
			}
		}
		if (token.is("(")) {
			levels.push(new Level());
			return i + 1;
		}
		if (token.is(")")) {
			if (levels.size() > 1) {
				levels.pop();
				if (levels.peek().tables) {
					return alias(i + 1);
				}
			}
			return i + 1;
		}
		if (token.is(";")) {
			levels.clear();
			levels.push(new Level());
			ctes.clear();
			return i + 1;
		}
		if (token.is(",")) {
			level.expectTable = level.tables;
			return i + 1;
		}
		if (token.kind() != Kind.WORD || token(i - 1).is(".") || token(i + 1).is(".")) {
			return i + 1;
		}
		return word(i, token, level);
	}

	private int word(int i, Token token, Level level) {
		Token previous = token(i - 1);
		Token following = token(i + 1);
		if (END_OF_TABLES.contains(token.upper())) {
			level.tables = false;
			level.insert = false;
		}
		switch (token.upper()) {
		case "SELECT" -> level.statement = true;
		case "UNION" -> level.cteRepeated = true;
		case "WITH" -> {
			if (!level.tables) {
				return commonTables(i + 1);
			}
		}
		case "FROM" -> {
			if (level.statement && !(previous.is("DISTINCT") && token(i - 2).is("IS", "NOT"))) {
				level.tables = true;
				level.expectTable = true;
				level.insert = false;
			}
		}
		case "JOIN", "STRAIGHT_JOIN" -> {
			// STRAIGHT_JOIN is also an option of SELECT
			level.expectTable = level.tables;
		}
		case "APPLY" -> level.expectTable = level.tables && previous.is("CROSS", "OUTER");
		case "USING" -> {
			if (level.statement && !following.is("(") || level.statement && token(i + 2).is("SELECT", "WITH")) {
				level.tables = true;
				level.expectTable = true;
			}
		}
		case "INSERT", "REPLACE", "MERGE" -> {
			if (!following.is("(") && !following.is(",")) {
				level.statement = true;
				level.insert = true;
				level.tables = false;
				if (isName(following) && !following.is("INTO", "TOP", "ALL", "FIRST", "IGNORE", "OVERWRITE", "OVERRIDING",
						"LOW_PRIORITY", "HIGH_PRIORITY", "DELAYED", "VALUES", "DEFAULT", "SELECT", "OR", "WHEN")) {
					return table(i + 1, true, names);
				}
			}
		}
		case "INTO" -> {
			// Not SELECT ... INTO, which names a variable or a new table
			if (level.insert) {
				level.expectTable = true;
			}
		}
		case "UPDATE" -> {
			if (!following.is("SET", "OF", "NOWAIT", "SKIP", "STATISTICS", ")", "")
					&& !previous.is("FOR", "KEY", "ON", "OR", ",")) {
				level.statement = true;
				level.insert = false;
				level.tables = true;
				int target = i + 1;
				while (token(target).is("ONLY", "LOW_PRIORITY", "IGNORE")) {
					target++;
				}
				if (token(target).is("TOP")) {
					target = skipParentheses(target + 1);
				}
				return isName(token(target)) ? table(target, false, targets) : target;
			}
		}
		case "DELETE" -> {
			level.statement = true;
			level.insert = false;
			int target = i + 1;
			while (token(target).is("LOW_PRIORITY", "QUICK", "IGNORE")) {
				target++;
			}
			if (token(target).is("TOP")) {
				target = skipParentheses(target + 1);
			}
			// DELETE a, b FROM ... of MySQL
			while (isName(token(target)) && !token(target).is("FROM", "WHERE", "ON", "WHEN")) {
				target = table(target, false, targets);
				if (token(target).is(".") && token(target + 1).is("*")) {
					target += 2;
				}
				if (!token(target).is(",")) {
					break;
				}
				target++;
			}
			return target;
		}
		case "TRUNCATE" -> {
			int target = following.is("TABLE") ? i + 2 : i + 1;
			if (isName(token(target))) {
				return table(target, false, names);
			}
		}
		default -> {
			// Other words do not change the state
		}
		}
		return i + 1;
	}

	/** Reads the names of {@code WITH a AS (...), b (x) AS (...)}; their bodies are read as usual. */
	private int commonTables(int start) {
		int i = token(start).is("RECURSIVE") ? start + 1 : start;
		int first = i;
		while (isName(token(i))) {
			String name = key(token(i).text());
			int body = i + 1;
			if (token(body).is("(")) {
				body = skipParentheses(body);
			}
			if (!token(body).is("AS")) {
				break;
			}
			body++;
			while (token(body).is("NOT", "MATERIALIZED")) {
				body++;
			}
			if (!token(body).is("(")) {
				break;
			}
			int end = skipParentheses(body);
			Level inner = new Level();
			inner.cte = name;
			levels.push(inner);
			int depth = levels.size();
			for (int j = body + 1; j < end - 1 && levels.size() >= depth;) {
				j = next(j);
			}
			while (levels.size() >= depth) {
				levels.pop();
			}
			ctes.add(name);
			i = end;
			// SEARCH and CYCLE clauses
			while (token(i).is("SEARCH", "CYCLE") || i > end && !token(i).is(",", "SELECT", "INSERT", "UPDATE", "DELETE",
					"MERGE", "(", "")) {
				i++;
			}
			if (!token(i).is(",")) {
				break;
			}
			i++;
		}
		return Math.max(i, first);
	}

	/** Reads a name and its alias, and adds the name unless it is something else. */
	private int table(int start, boolean insert, Set<List<String>> into) {
		List<String> parts = new ArrayList<>();
		int i = start;
		parts.add(token(i).text());
		i++;
		while (token(i).is(".")) {
			i++;
			if (token(i).is(".")) {
				parts.add("");
			} else if (isName(token(i))) {
				parts.add(token(i).text());
				i++;
			} else {
				i--;
				break;
			}
		}
		boolean remote = false;
		if (token(i).is("@")) {
			// Database link of Oracle
			remote = true;
			i += 2;
			while (token(i).is(".")) {
				i += 2;
			}
		}
		boolean function = token(i).is("(") && !insert;
		if (function) {
			// CONTAINERS (table) of Oracle is not a function
			i = argumentsEnd(i, parts.size() == 1 && token(start).is("CONTAINERS"));
		} else if (!remote && !isCommonTable(parts) && !(parts.size() == 1 && token(start).is("DUAL"))) {
			into.add(List.copyOf(parts));
		}
		return insert ? i : alias(i);
	}

	/** A function can contain queries; read them before going on. */
	private int argumentsEnd(int open, boolean tableArgument) {
		int end = skipParentheses(open);
		Level arguments = new Level();
		arguments.expectTable = tableArgument;
		levels.push(arguments);
		int depth = levels.size();
		for (int j = open + 1; j < end - 1 && levels.size() >= depth;) {
			j = next(j);
		}
		while (levels.size() >= depth) {
			levels.pop();
		}
		return end;
	}

	private int alias(int i) {
		int at = token(i).is("*") ? i + 1 : i;
		if (token(at).is("AS") && isName(token(at + 1))) {
			at++;
		} else if (!isName(token(at))
				|| token(at).kind() == Kind.WORD && NOT_ALIAS.contains(token(at).upper())) {
			return at;
		}
		aliases.add(key(token(at).text()));
		at++;
		// Column names of the alias, but not the hints of SQL Server
		return token(at).is("(") ? skipParentheses(at) : at;
	}

	private boolean isCommonTable(List<String> parts) {
		if (parts.size() > 1) {
			return false;
		}
		String name = key(parts.getFirst());
		if (ctes.contains(name)) {
			return true;
		}
		// Only the part after UNION can refer to the expression itself. Before it the name is a table
		for (Level level : levels) {
			if (name.equals(level.cte)) {
				return level.cteRepeated;
			}
		}
		return false;
	}

	private int skipParentheses(int open) {
		if (!token(open).is("(")) {
			return open;
		}
		int depth = 0;
		for (int i = open; i < tokens.size(); i++) {
			if (token(i).is("(")) {
				depth++;
			} else if (token(i).is(")") && --depth == 0) {
				return i + 1;
			}
		}
		return tokens.size();
	}

	private Token token(int i) {
		return i >= 0 && i < tokens.size() ? tokens.get(i) : END;
	}

	private static boolean isName(Token token) {
		return token.kind() != Kind.SYMBOL;
	}

	private static String key(String name) {
		return name.toLowerCase(Locale.ROOT);
	}

	private static List<Token> tokenize(String sql) {
		List<Token> result = new ArrayList<>();
		int length = sql.length();
		for (int i = 0; i < length;) {
			char c = sql.charAt(i);
			if (Character.isWhitespace(c)) {
				i++;
			} else if (c == '"' || c == '`' || c == '[' && isBracketName(result)) {
				char close = c == '[' ? ']' : c;
				StringBuilder name = new StringBuilder();
				i++;
				while (i < length) {
					if (sql.charAt(i) == close) {
						if (i + 1 >= length || sql.charAt(i + 1) != close) {
							break;
						}
						i++;
					}
					name.append(sql.charAt(i++));
				}
				i++;
				result.add(new Token(Kind.QUOTED, name.toString(), ""));
			} else if (Character.isLetter(c) || c == '_' || c == '#') {
				int start = i;
				while (i < length && (Character.isLetterOrDigit(sql.charAt(i)) || "_$#".indexOf(sql.charAt(i)) >= 0)) {
					i++;
				}
				String word = sql.substring(start, i);
				result.add(new Token(Kind.WORD, word, word.toUpperCase(Locale.ROOT)));
			} else {
				int start = i++;
				if (c == ':' || c == '$' || c == '@' && (i >= length || !isLink(result))) {
					// Parameters and variables
					while (i < length && (Character.isLetterOrDigit(sql.charAt(i)) || "_$@".indexOf(sql.charAt(i)) >= 0)) {
						i++;
					}
				}
				String symbol = sql.substring(start, i);
				result.add(new Token(Kind.SYMBOL, symbol, symbol));
			}
		}
		return result;
	}

	/** An array of PostgreSQL follows a name or a parenthesis; a name of SQL Server does not. */
	private static boolean isBracketName(List<Token> before) {
		if (before.isEmpty()) {
			return true;
		}
		Token last = before.getLast();
		return !last.is("ARRAY", ")", "]", "?");
	}

	/** Whether {@code @} can start a database link: after a name that follows a table word. */
	private static boolean isLink(List<Token> before) {
		int name = before.size() - 1;
		while (name > 1 && before.get(name - 1).is(".")) {
			name -= 2;
		}
		return name > 0 && isName(before.get(name)) && !NOT_ALIAS.contains(before.get(name).upper())
				&& before.get(name - 1).is("FROM", "JOIN", ",", "INTO", "UPDATE", "USING");
	}
}
