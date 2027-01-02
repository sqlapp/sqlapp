/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.util;

import java.util.ArrayDeque;
import java.util.Deque;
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
 * {@code BEGIN ... END} compound blocks and the control statements
 * {@code IF ... END IF}, {@code LOOP ... END LOOP}, {@code WHILE ... END WHILE},
 * {@code REPEAT ... END REPEAT}, {@code FOR ... END FOR} and
 * {@code CASE ... END CASE}, nested or at the top level of the script.
 * {@code BEGIN TRANSACTION} and {@code BEGIN;} do not open a block.
 * </p>
 */
public class BigQuerySqlSplitter extends SqlSplitter {

	private static final Set<String> CONTROL_STATEMENTS = Set.of("IF", "LOOP", "WHILE", "REPEAT", "FOR");

	/** Words after which a new statement starts inside a block. */
	private static final Set<String> STATEMENT_OPENERS = Set.of("THEN", "ELSE", "DO", "LOOP", "REPEAT", "BEGIN");

	private enum Block {
		STATEMENT, CASE_EXPRESSION
	}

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
		final Deque<Block> blocks = new ArrayDeque<>();
		boolean statementStart = true;
		boolean label = false;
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
				statementStart = false;
				final int endPos = consumeQuoted(input, quotePos, q, !isRaw);
				current.append(input, i, endPos);
				i = endPos;
				continue;
			}

			// Triple-quoted strings, single/double quoted strings, or backtick identifiers
			if (c == '\'' || c == '"' || c == '`') {
				hasCode = true;
				statementStart = false;
				final int endPos = consumeQuoted(input, i, c, true);
				current.append(input, i, endPos);
				i = endPos;
				continue;
			}

			if (c == '(') {
				hasCode = true;
				statementStart = false;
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
				final boolean first = statementStart;
				statementStart = false;
				label = first;
				while (i < len && (Character.isLetterOrDigit(input.charAt(i)) || input.charAt(i) == '_')) {
					i++;
				}
				final String word = input.substring(start, i);
				final String upper = word.toUpperCase(Locale.ROOT);
				if (parenDepth == 0) {
					final boolean expression = blocks.peek() == Block.CASE_EXPRESSION;
					if ("BEGIN".equals(upper)) {
						if (!isTransactionStart(input, i)) {
							blocks.push(Block.STATEMENT);
							statementStart = true;
						}
					} else if ("CASE".equals(upper)) {
						blocks.push(first ? Block.STATEMENT : Block.CASE_EXPRESSION);
					} else if (first && CONTROL_STATEMENTS.contains(upper)) {
						blocks.push(Block.STATEMENT);
						statementStart = STATEMENT_OPENERS.contains(upper);
					} else if ("END".equals(upper) && !blocks.isEmpty()) {
						blocks.pop();
						final String nextWord = expression ? null : peekNextWord(input, i);
						if (nextWord != null && ("CASE".equals(nextWord) || CONTROL_STATEMENTS.contains(nextWord))) {
							// END IF and the like: the second word does not open a block.
							i = input.toUpperCase(Locale.ROOT).indexOf(nextWord, i) + nextWord.length();
							current.append(input, start, i);
							continue;
						}
					} else if (!expression && STATEMENT_OPENERS.contains(upper)) {
						statementStart = true;
					}
				}
				current.append(word);
				continue;
			}

			// Top-level statement terminator
			if (c == ';' && blocks.isEmpty() && parenDepth == 0) {
				final String stmt = current.toString().trim();
				if (!stmt.isEmpty() && hasCode) {
					results.add(new SplitResult(TextType.SQL, stmt));
				}
				current.setLength(0);
				hasCode = false;
				statementStart = true;
				i++;
				continue;
			}

			if (!Character.isWhitespace(c)) {
				hasCode = true;
				// A semicolon inside a block and "label:" are followed by a statement.
				statementStart = c == ';' || c == ':' && label;
				label = false;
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

	private static boolean isTransactionStart(final String input, final int from) {
		final int next = skipBlanksAndComments(input, from);
		return next >= input.length() || input.charAt(next) == ';'
				|| input.regionMatches(true, next, "TRANSACTION", 0, "TRANSACTION".length());
	}

	private static int skipBlanksAndComments(final String input, final int from) {
		int i = from;
		while (i < input.length()) {
			final char c = input.charAt(i);
			if (Character.isWhitespace(c)) {
				i++;
			} else if (c == '#' || input.startsWith("--", i)) {
				final int end = input.indexOf('\n', i);
				i = end < 0 ? input.length() : end;
			} else if (input.startsWith("/*", i)) {
				final int end = input.indexOf("*/", i + 2);
				i = end < 0 ? input.length() : end + 2;
			} else {
				break;
			}
		}
		return i;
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
