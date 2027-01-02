/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.util;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.util.SqlSplitter;
import dev.sqlapp.util.CommonUtils;

/**
 * GoogleSQL script splitter for BigQuery.
 * <p>
 * Preserves semicolons inside single/double/triple-quoted string literals
 * (including raw {@code r'...'} / {@code R"..."} strings), backtick
 * identifiers, {@code --} / {@code #} / {@code /* ... *&#47;} comments, and
 * {@code BEGIN ... END} compound blocks (including nested
 * {@code IF ... END IF}, {@code LOOP ... END LOOP}, {@code WHILE ... END WHILE},
 * {@code REPEAT ... END REPEAT}, {@code FOR ... END FOR}, and
 * {@code CASE ... END} constructs).
 * </p>
 */
public class BigQuerySqlSplitter extends SqlSplitter {

	private static final Set<String> END_QUALIFIERS = Set.of("IF", "LOOP", "WHILE", "REPEAT", "FOR");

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

			// Raw / byte string prefixes: r'...', R"...", rb'...', br'...', b'...', B"..."
			final int prefixLen = stringPrefixLength(input, i);
			if (prefixLen > 0) {
				final String prefix = input.substring(i, i + prefixLen).toLowerCase(Locale.ROOT);
				final boolean isRaw = prefix.indexOf('r') >= 0;
				final int quotePos = i + prefixLen;
				final char q = input.charAt(quotePos);
				hasCode = true;
				final int endPos = consumeQuoted(input, quotePos, q, !isRaw);
				current.append(input, i, endPos);
				i = endPos;
				continue;
			}

			// Triple-quoted strings, single/double quoted strings, or backtick identifiers
			if (c == '\'' || c == '"' || c == '`') {
				hasCode = true;
				final int endPos = consumeQuoted(input, i, c, true);
				current.append(input, i, endPos);
				i = endPos;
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

			// Track BEGIN / CASE ... END depth outside parens, ignoring END IF / END LOOP / etc.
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
						final String nextWord = peekNextWord(input, i);
						if (nextWord == null || !END_QUALIFIERS.contains(nextWord)) {
							blockDepth--;
						}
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

	private static int stringPrefixLength(final String input, final int pos) {
		if (pos > 0 && (Character.isLetterOrDigit(input.charAt(pos - 1)) || input.charAt(pos - 1) == '_')) {
			return 0;
		}
		final int len = input.length();
		if (pos + 2 < len) {
			final char c0 = Character.toLowerCase(input.charAt(pos));
			final char c1 = Character.toLowerCase(input.charAt(pos + 1));
			final char q = input.charAt(pos + 2);
			if (((c0 == 'r' && c1 == 'b') || (c0 == 'b' && c1 == 'r')) && (q == '\'' || q == '"')) {
				return 2;
			}
		}
		if (pos + 1 < len) {
			final char c0 = Character.toLowerCase(input.charAt(pos));
			final char q = input.charAt(pos + 1);
			if ((c0 == 'r' || c0 == 'b') && (q == '\'' || q == '"')) {
				return 1;
			}
		}
		return 0;
	}

	private static int consumeQuoted(final String input, final int quotePos, final char quote,
			final boolean allowBackslashEscape) {
		final int len = input.length();
		final boolean triple = quote != '`' && quotePos + 2 < len && input.charAt(quotePos + 1) == quote
				&& input.charAt(quotePos + 2) == quote;
		int i = quotePos + (triple ? 3 : 1);
		while (i < len) {
			final char ch = input.charAt(i);
			if (allowBackslashEscape && ch == '\\' && i + 1 < len) {
				i += 2;
				continue;
			}
			if (triple) {
				if (ch == quote && i + 2 < len && input.charAt(i + 1) == quote && input.charAt(i + 2) == quote) {
					return i + 3;
				}
				i++;
			} else {
				i++;
				if (ch == quote) {
					return i;
				}
			}
		}
		return len;
	}

	private static String peekNextWord(final String input, final int from) {
		final int len = input.length();
		int i = from;
		while (i < len && Character.isWhitespace(input.charAt(i))) {
			i++;
		}
		if (i >= len || !(Character.isLetter(input.charAt(i)) || input.charAt(i) == '_')) {
			return null;
		}
		final int start = i;
		while (i < len && (Character.isLetterOrDigit(input.charAt(i)) || input.charAt(i) == '_')) {
			i++;
		}
		return input.substring(start, i).toUpperCase(Locale.ROOT);
	}
}
