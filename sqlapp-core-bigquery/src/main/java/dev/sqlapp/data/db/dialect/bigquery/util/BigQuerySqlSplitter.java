/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.util;

import java.util.List;
import java.util.Locale;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.util.SqlSplitter;
import dev.sqlapp.util.CommonUtils;

/**
 * GoogleSQL script splitter for BigQuery.
 * <p>
 * Preserves semicolons inside single/double/triple-quoted string literals,
 * backtick identifiers, {@code --} / {@code #} / {@code /* ... *&#47;} comments,
 * and {@code BEGIN ... END} compound blocks (such as stored procedures).
 * </p>
 */
public class BigQuerySqlSplitter extends SqlSplitter {

	public BigQuerySqlSplitter(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public List<SplitResult> parse(final String input) {
		final List<SplitResult> results = CommonUtils.list();
		if (CommonUtils.isEmpty(input)) {
			return results;
		}
		final StringBuilder current = new StringBuilder();
		final int len = input.length();
		int blockDepth = 0;
		int parenDepth = 0;
		boolean hasCode = false;

		int i = 0;
		while (i < len) {
			final char c = input.charAt(i);

			// Line comments: -- or #
			if ((c == '-' && i + 1 < len && input.charAt(i + 1) == '-') || c == '#') {
				final int start = i;
				while (i < len && input.charAt(i) != '\n') {
					i++;
				}
				current.append(input, start, i);
				continue;
			}

			// Block comments: /* ... */
			if (c == '/' && i + 1 < len && input.charAt(i + 1) == '*') {
				final int start = i;
				i += 2;
				while (i + 1 < len && !(input.charAt(i) == '*' && input.charAt(i + 1) == '/')) {
					i++;
				}
				i = Math.min(len, i + 2);
				current.append(input, start, i);
				continue;
			}

			// Triple-quoted strings: """...""" or '''...'''
			if ((c == '"' || c == '\'') && i + 2 < len && input.charAt(i + 1) == c && input.charAt(i + 2) == c) {
				hasCode = true;
				final int start = i;
				i += 3;
				while (i < len) {
					final char ch = input.charAt(i);
					if (ch == '\\' && i + 1 < len) {
						i += 2;
						continue;
					}
					if (ch == c && i + 2 < len && input.charAt(i + 1) == c && input.charAt(i + 2) == c) {
						i += 3;
						break;
					}
					i++;
				}
				current.append(input, start, i);
				continue;
			}

			// Single/double quoted strings or backtick identifiers
			if (c == '\'' || c == '"' || c == '`') {
				hasCode = true;
				final int start = i;
				i++;
				while (i < len) {
					final char ch = input.charAt(i);
					if (ch == '\\' && i + 1 < len) {
						i += 2;
						continue;
					}
					i++;
					if (ch == c) {
						break;
					}
				}
				current.append(input, start, i);
				continue;
			}

			if (c == '(') {
				hasCode = true;
				parenDepth++;
				current.append(c);
				i++;
				continue;
			}
			if (c == ')') {
				hasCode = true;
				if (parenDepth > 0) {
					parenDepth--;
				}
				current.append(c);
				i++;
				continue;
			}

			// Track BEGIN / CASE ... END depth outside parens
			if (Character.isLetter(c) || c == '_') {
				hasCode = true;
				final int start = i;
				while (i < len && (Character.isLetterOrDigit(input.charAt(i)) || input.charAt(i) == '_')) {
					i++;
				}
				final String word = input.substring(start, i);
				final String upper = word.toUpperCase(Locale.ROOT);
				if (parenDepth == 0) {
					if ("BEGIN".equals(upper) || "CASE".equals(upper)) {
						blockDepth++;
					} else if ("END".equals(upper) && blockDepth > 0) {
						blockDepth--;
					}
				}
				current.append(word);
				continue;
			}

			// Top-level statement terminator
			if (c == ';' && blockDepth == 0 && parenDepth == 0) {
				final String stmt = current.toString().trim();
				if (!stmt.isEmpty() && hasCode) {
					results.add(new SplitResult(TextType.SQL, stmt));
				}
				current.setLength(0);
				hasCode = false;
				i++;
				continue;
			}

			if (!Character.isWhitespace(c)) {
				hasCode = true;
			}
			current.append(c);
			i++;
		}

		final String tail = current.toString().trim();
		if (!tail.isEmpty() && hasCode) {
			results.add(new SplitResult(TextType.SQL, tail));
		}
		return results;
	}
}
