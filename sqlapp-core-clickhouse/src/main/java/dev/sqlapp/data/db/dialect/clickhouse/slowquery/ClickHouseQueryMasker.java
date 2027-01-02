/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.slowquery;

import java.util.Locale;
import dev.sqlapp.data.db.slowquery.SqlLiteralMasker;

/** ClickHouse lexical preprocessing before shared numeric masking/fingerprinting. */
final class ClickHouseQueryMasker {
	private ClickHouseQueryMasker() { }

	static SqlLiteralMasker.Result mask(String sql) {
		if (sql == null)
			return SqlLiteralMasker.Result.notMaskable();
		StringBuilder out = new StringBuilder(sql.length());
		String firstWord = null;
		boolean ended = false;
		for (int i = 0; i < sql.length();) {
			char c = sql.charAt(i);
			if (Character.isWhitespace(c)) { out.append(c); i++; continue; }
			if (c == '#' || i + 1 < sql.length() && (c == '-' && sql.charAt(i + 1) == '-'
					|| c == '/' && sql.charAt(i + 1) == '/')) {
				while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') i++;
				out.append(' ');
				continue;
			}
			if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
				int depth = 1;
				for (i += 2; i < sql.length() && depth > 0;) {
					if (i + 1 < sql.length() && sql.charAt(i) == '/' && sql.charAt(i + 1) == '*') { depth++; i += 2; }
					else if (i + 1 < sql.length() && sql.charAt(i) == '*' && sql.charAt(i + 1) == '/') { depth--; i += 2; }
					else i++;
				}
				if (depth != 0)
					return SqlLiteralMasker.Result.notMaskable();
				out.append(' ');
				continue;
			}
			if (ended)
				return SqlLiteralMasker.Result.notMaskable();
			if (c == ';') { ended = true; out.append(c); i++; continue; }
			if (c == '\'') {
				int end = quoteEnd(sql, i, c, true);
				if (end < 0)
					return SqlLiteralMasker.Result.notMaskable();
				out.append('?'); i = end; continue;
			}
			if (c == '`' || c == '"') {
				// Shared identifier masking does not interpret ClickHouse backslash escapes.
				int end = quoteEnd(sql, i, c, false);
				if (end < 0)
					return SqlLiteralMasker.Result.notMaskable();
				out.append(sql, i, end); i = end; continue;
			}
			if (c == '$') {
				int tagEnd = sql.indexOf('$', i + 1);
				if (tagEnd < 0 || !sql.substring(i + 1, tagEnd).matches("(?:[A-Za-z_][A-Za-z0-9_]*)?"))
					return SqlLiteralMasker.Result.notMaskable();
				String delimiter = sql.substring(i, tagEnd + 1);
				int end = sql.indexOf(delimiter, tagEnd + 1);
				if (end < 0)
					return SqlLiteralMasker.Result.notMaskable();
				out.append('?'); i = end + delimiter.length(); continue;
			}
			if (c == '\\')
				return SqlLiteralMasker.Result.notMaskable();
			if (Character.isLetter(c) || c == '_') {
				int start = i++;
				while (i < sql.length() && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) i++;
				String word = sql.substring(start, i).toUpperCase(Locale.ROOT);
				if (firstWord == null)
					firstWord = word;
				if (word.equals("INSERT"))
					return SqlLiteralMasker.Result.notMaskable(); // FORMAT/VALUES payload is not SQL text.
				out.append(sql, start, i);
			} else { out.append(c); i++; }
		}
		if (!"SELECT".equals(firstWord) && !"WITH".equals(firstWord))
			return SqlLiteralMasker.Result.notMaskable();
		String settingsMasked = maskSettings(out.toString());
		return settingsMasked == null ? SqlLiteralMasker.Result.notMaskable()
				: SqlLiteralMasker.mask(settingsMasked, SqlLiteralMasker.Options.H2);
	}

	/** SETTINGS accepts bare identifiers as string values; generic SQL masking cannot distinguish them. */
	private static String maskSettings(String sql) {
		StringBuilder out = new StringBuilder(sql.length());
		for (int i = 0; i < sql.length();) {
			char c = sql.charAt(i);
			if (c == '`' || c == '"') {
				int end = quoteEnd(sql, i, c, false);
				out.append(sql, i, end); i = end; continue;
			}
			if (!Character.isLetter(c) && c != '_') { out.append(c); i++; continue; }
			int start = i++;
			while (i < sql.length() && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) i++;
			out.append(sql, start, i);
			if (!sql.substring(start, i).equalsIgnoreCase("SETTINGS") || assignmentEquals(sql, i) < 0)
				continue;
			while (true) {
				int equal = assignmentEquals(sql, i);
				if (equal < 0)
					return null;
				out.append(sql, i, equal + 1).append(" ?");
				int valueStart = skipSpace(sql, equal + 1);
				int end = valueEnd(sql, valueStart);
				if (end <= valueStart)
					return null;
				i = end;
				if (i < sql.length() && Character.isLetter(sql.charAt(i)))
					out.append(' ');
				if (i == sql.length() || sql.charAt(i) != ',')
					break;
				out.append(','); i++;
			}
		}
		return out.toString();
	}

	private static int assignmentEquals(String sql, int start) {
		int i = skipSpace(sql, start);
		if (i == sql.length()) return -1;
		if (sql.charAt(i) == '`' || sql.charAt(i) == '"')
			i = quoteEnd(sql, i, sql.charAt(i), false);
		else {
			if (!Character.isLetter(sql.charAt(i)) && sql.charAt(i) != '_') return -1;
			for (i++; i < sql.length() && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_'); i++) { }
		}
		if (i < 0) return -1;
		i = skipSpace(sql, i);
		return i < sql.length() && sql.charAt(i) == '=' ? i : -1;
	}

	private static int valueEnd(String sql, int start) {
		int depth = 0;
		for (int i = start; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (c == '`' || c == '"') { i = quoteEnd(sql, i, c, false) - 1; continue; }
			if (c == '(' || c == '[' || c == '{') depth++;
			else if (c == ')' || c == ']' || c == '}') { if (depth-- == 0) return i; }
			else if (depth == 0 && (c == ',' || c == ';')) return i;
			else if (depth == 0 && i > start && Character.isWhitespace(sql.charAt(i - 1)) && Character.isLetter(c)) {
				int end = i + 1;
				while (end < sql.length() && Character.isLetter(sql.charAt(end))) end++;
				String word = sql.substring(i, end).toUpperCase(Locale.ROOT);
				if (word.equals("FORMAT") || word.equals("INTO") || word.equals("UNION")) return i;
			}
		}
		return depth == 0 ? sql.length() : -1;
	}

	private static int skipSpace(String sql, int start) {
		while (start < sql.length() && Character.isWhitespace(sql.charAt(start))) start++;
		return start;
	}

	private static int quoteEnd(String sql, int start, char quote, boolean backslash) {
		for (int i = start + 1; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (c == '\\') {
				if (!backslash || i + 1 == sql.length()) return -1;
				i++;
			} else if (c == quote) {
				if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) i++;
				else return i + 1;
			}
		}
		return -1;
	}
}
