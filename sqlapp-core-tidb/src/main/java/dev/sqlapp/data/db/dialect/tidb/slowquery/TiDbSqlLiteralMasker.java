/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.slowquery;

import dev.sqlapp.data.db.slowquery.SqlLiteralMasker;

/** TiDB lexical preprocessing followed by the shared numeric-literal masker. */
public final class TiDbSqlLiteralMasker {
	private TiDbSqlLiteralMasker() { }

	public static SqlLiteralMasker.Result mask(String sql) {
		if (sql == null) return SqlLiteralMasker.Result.notMaskable();
		var normalized = new StringBuilder();
		for (int i = 0; i < sql.length();) {
			char c = sql.charAt(i);
			if (c == '\'' || c == '"' || c == '`') {
				char quote = c;
				boolean identifier = quote == '`';
				var contents = new StringBuilder();
				boolean closed = false;
				for (i++; i < sql.length(); i++) {
					c = sql.charAt(i);
					// SQL modes of captured statements are unknown: never guess escape boundaries.
					if (c == '\\') return SqlLiteralMasker.Result.notMaskable();
					if (c == quote) {
						if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) { contents.append(c); i++; }
						else { closed = true; i++; break; }
					} else contents.append(c);
				}
				if (!closed) return SqlLiteralMasker.Result.notMaskable();
				if (identifier) normalized.append('"').append(contents.toString().replace("\"", "\"\"")).append('"');
				else normalized.append(" ? ");
			} else if (c == '#' || (c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-')) {
				while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') i++;
				normalized.append(' ');
			} else if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
				int end = sql.indexOf("*/", i + 2);
				if (end < 0) return SqlLiteralMasker.Result.notMaskable();
				i = end + 2;
				normalized.append(' ');
			} else { normalized.append(c); i++; }
		}
		return SqlLiteralMasker.mask(normalized.toString(), new SqlLiteralMasker.Options(false, false, false, true, true));
	}
}
