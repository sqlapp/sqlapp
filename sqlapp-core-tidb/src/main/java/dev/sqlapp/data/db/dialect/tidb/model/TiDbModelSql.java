/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.model;

/** TiDB can evaluate expressions while deriving view column metadata. */
final class TiDbModelSql {
	private TiDbModelSql() { }
	static boolean isPure(String sql) {
		return isPure(sql, true) && isPure(sql, false);
	}
	private static boolean isPure(String sql, boolean backslashEscapes) {
		if (sql == null) return false;
		StringBuilder tokens = new StringBuilder();
		for (int i = 0; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (c == '\'' || c == '"' || c == '`') {
				char quote = c;
				while (++i < sql.length()) {
					c = sql.charAt(i);
					if (c == '\\' && quote != '`' && backslashEscapes) { i++; continue; }
					if (c == quote) {
						if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) { i++; }
						else break;
					} else if (quote == '`' || quote == '"') tokens.append(c);
				}
				tokens.append(' ');
				continue;
			}
			if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
				if (sql.startsWith("/*!", i) || sql.startsWith("/*T!", i)) return false;
				int end = sql.indexOf("*/", i + 2);
				if (end < 0) return false;
				i = end + 1;
				tokens.append(' ');
				continue;
			}
			if (c == '#' || c == '-' && i + 2 < sql.length() && sql.charAt(i + 1) == '-'
					&& Character.isWhitespace(sql.charAt(i + 2))) {
				int end = sql.indexOf('\n', i);
				if (end < 0) break;
				i = end;
				tokens.append(' ');
				continue;
			}
			tokens.append(c);
		}
		return !java.util.regex.Pattern.compile("(?is)\\b(GET_LOCK|RELEASE_LOCK|RELEASE_ALL_LOCKS|NEXTVAL|SETVAL|LAST_INSERT_ID|SLEEP|BENCHMARK)\\s*\\("
				+ "|\\bNEXT\\s+VALUE\\s+FOR\\b|:=|\\bINTO\\s+@").matcher(tokens).find();
	}
}
