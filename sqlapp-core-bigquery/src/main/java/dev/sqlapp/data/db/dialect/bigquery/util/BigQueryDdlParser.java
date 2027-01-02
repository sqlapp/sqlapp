/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.util;

import java.util.Locale;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.bigquery.sql.BigQueryCreateTableFactory;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * Extracts table-level clauses from BigQuery {@code INFORMATION_SCHEMA.TABLES.ddl}
 * that are not individually exposed in {@code INFORMATION_SCHEMA.COLUMNS}, such
 * as expression-based {@code PARTITION BY} clauses (e.g.
 * {@code PARTITION BY DATE(created_at)} or {@code RANGE_BUCKET(...)}).
 */
public final class BigQueryDdlParser {

	private BigQueryDdlParser() {
	}

	/**
	 * Enriches {@code table} with the {@code PARTITION BY} expression found in its
	 * DDL definition, if present.
	 */
	public static void enrich(final Table table, final String ddl) {
		if (table == null || CommonUtils.isEmpty(ddl)) {
			return;
		}
		final String partitionExpr = extractPartitionBy(ddl);
		if (!CommonUtils.isEmpty(partitionExpr)) {
			table.getSpecifics().put(BigQueryCreateTableFactory.PARTITION_BY, partitionExpr);
		}
	}

	/**
	 * Extracts the expression after top-level {@code PARTITION BY} up to the next
	 * top-level clause ({@code CLUSTER BY}, {@code OPTIONS}, {@code AS}, or
	 * {@code ;}).
	 */
	public static String extractPartitionBy(final String ddl) {
		if (CommonUtils.isEmpty(ddl)) {
			return null;
		}
		final String upper = ddl.toUpperCase(Locale.ROOT);
		int depth = 0;
		boolean inSingle = false;
		boolean inDouble = false;
		boolean inBacktick = false;
		int exprStart = -1;

		for (int i = 0; i < ddl.length(); i++) {
			final char c = ddl.charAt(i);
			if (inSingle) {
				if (c == '\\' && i + 1 < ddl.length()) {
					i++;
				} else if (c == '\'') {
					inSingle = false;
				}
				continue;
			}
			if (inDouble) {
				if (c == '\\' && i + 1 < ddl.length()) {
					i++;
				} else if (c == '"') {
					inDouble = false;
				}
				continue;
			}
			if (inBacktick) {
				if (c == '\\' && i + 1 < ddl.length()) {
					i++;
				} else if (c == '`') {
					inBacktick = false;
				}
				continue;
			}
			if (c == '\'') {
				inSingle = true;
				continue;
			}
			if (c == '"') {
				inDouble = true;
				continue;
			}
			if (c == '`') {
				inBacktick = true;
				continue;
			}
			if (c == '(') {
				depth++;
				continue;
			}
			if (c == ')') {
				if (depth > 0) {
					depth--;
				}
				continue;
			}
			if (depth != 0) {
				continue;
			}
			if (exprStart < 0) {
				if (matchesKeyword(upper, i, "PARTITION BY")) {
					exprStart = i + "PARTITION BY".length();
					i = exprStart - 1;
				}
			} else {
				if (c == ';' || matchesKeyword(upper, i, "CLUSTER BY") || matchesKeyword(upper, i, "OPTIONS")
						|| matchesKeyword(upper, i, "AS")) {
					final String expr = ddl.substring(exprStart, i).trim();
					return expr.isEmpty() ? null : expr;
				}
			}
		}
		if (exprStart >= 0) {
			final String expr = ddl.substring(exprStart).trim();
			return expr.endsWith(";") ? expr.substring(0, expr.length() - 1).trim() : (expr.isEmpty() ? null : expr);
		}
		return null;
	}

	private static final Pattern VIEW_COLUMN_LIST = Pattern
			.compile("^\\s*CREATE\\s+(?:OR\\s+REPLACE\\s+)?VIEW\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?[^\\s(]+\\s*\\(.*",
					Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	/** Whether the view names its columns, which the query alone cannot recreate. */
	public static boolean hasViewColumnList(final String ddl) {
		return ddl != null && VIEW_COLUMN_LIST.matcher(ddl).matches();
	}

	private static boolean matchesKeyword(final String upper, final int index, final String keyword) {
		if (!upper.startsWith(keyword, index)) {
			return false;
		}
		if (index > 0 && isIdentChar(upper.charAt(index - 1))) {
			return false;
		}
		final int end = index + keyword.length();
		if (end < upper.length() && isIdentChar(upper.charAt(end))) {
			return false;
		}
		return true;
	}

	private static boolean isIdentChar(final char c) {
		return Character.isLetterOrDigit(c) || c == '_';
	}
}
