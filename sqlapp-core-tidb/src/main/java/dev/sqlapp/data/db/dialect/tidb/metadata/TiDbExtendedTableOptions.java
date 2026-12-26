/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.data.schemas.Table;

/** Physical table options absent from the bulk TiDB TABLES catalog. */
public final class TiDbExtendedTableOptions {
	private TiDbExtendedTableOptions() { }

	public static void read(Table table, String ddl) {
		String tail = tail(ddl).replaceAll("/\\*T!\\[[^]]*]", " ").replace("/*T!", " ").replace("*/", " ");
		// Server-escaped COMMENT text is not table-option syntax.
		tail = tail.replaceAll("(?is)\\bCOMMENT\\s*=\\s*'(?:\\\\.|''|[^'])*'", " ");
		for (String option : java.util.List.of(TiDB.AUTO_ID_CACHE, TiDB.PRE_SPLIT_REGIONS)) {
			var value = visible(Pattern.compile("(?i)\\b" + option + "\\s*=\\s*(\\d+)"), tail);
			if (value != null) table.getSpecifics().put(option, value.group(1));
		}
		var ttl = visible(Pattern.compile("(?i)\\bTTL\\s*=\\s*`((?:``|[^`])+)`\\s*\\+\\s*INTERVAL\\s+('?\\d+'?)\\s+"
				+ "(YEAR|MONTH|WEEK|DAY|HOUR|MINUTE|SECOND)\\b"), tail);
		if (ttl != null) {
			table.getSpecifics().put(TiDB.TTL_COLUMN, ttl.group(1).replace("``", "`"));
			table.getSpecifics().put(TiDB.TTL_INTERVAL, ttl.group(2).replace("'", ""));
			table.getSpecifics().put(TiDB.TTL_UNIT, ttl.group(3).toUpperCase(java.util.Locale.ROOT));
		} else if (visible(Pattern.compile("(?i)\\bTTL\\s*="), tail) != null) {
			throw new IllegalStateException("Unsupported TiDB TTL interval on " + table.getName()
					+ ": expected a positive integer interval; preserve the complete table definition instead");
		}
		for (String option : java.util.List.of(TiDB.TTL_ENABLE, TiDB.TTL_JOB_INTERVAL)) {
			var value = visible(Pattern.compile("(?i)\\b" + option + "\\s*=\\s*'([^']*)'"), tail);
			if (value != null) table.getSpecifics().put(option, value.group(1));
		}
	}


	private static Matcher visible(Pattern pattern, String sql) {
		var matcher = pattern.matcher(sql);
		while (matcher.find()) {
			char quote = 0;
			for (int i = 0; i < matcher.start(); i++) {
				char c = sql.charAt(i);
				if (quote != 0) {
					if (c == '\\' && quote != '`') { i++; continue; }
					if (c == quote) {
						if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) i++;
						else quote = 0;
					}
				} else if (c == '\'' || c == '"' || c == '`') quote = c;
			}
			if (quote == 0) return matcher;
		}
		return null;
	}

	/** Finds the outer column-list end without matching punctuation in defaults or comments. */
	static String tail(String ddl) {
		int depth = 0;
		boolean opened = false;
		char quote = 0;
		for (int i = 0; i < ddl.length(); i++) {
			char c = ddl.charAt(i);
			if (quote != 0) {
				if (c == '\\' && quote != '`') { i++; continue; }
				if (c == quote) {
					if (i + 1 < ddl.length() && ddl.charAt(i + 1) == quote) i++;
					else quote = 0;
				}
				continue;
			}
			if (c == '\'' || c == '"' || c == '`') { quote = c; continue; }
			if (c == '/' && i + 1 < ddl.length() && ddl.charAt(i + 1) == '*') {
				int end = ddl.indexOf("*/", i + 2);
				if (end < 0) throw new IllegalStateException("Unterminated TiDB DDL comment");
				i = end + 1;
				continue;
			}
			if (c == '(') { depth++; opened = true; }
			if (c == ')' && --depth == 0 && opened) return ddl.substring(i + 1);
		}
		throw new IllegalStateException("Cannot locate the TiDB table-option list");
	}
}
