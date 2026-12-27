/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.sql;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Single-pass, linear-time SQL lexical scanner without regular expressions.
 * <p>
 * Reports token kind, source offsets ({@code start}, {@code end}) and whether a
 * literal or comment reached the end of input without a closing delimiter.
 * Parenthesis balance is not enforced here because unevaluated templates may
 * contain alternative fragments across branches.
 * </p>
 */
public final class SqlScanner {

	/** Lexical token kind. */
	public enum Kind {
		WHITESPACE, WORD, NUMBER, SYMBOL, STRING_LITERAL, QUOTED_IDENTIFIER, LINE_COMMENT, BLOCK_COMMENT
	}

	/** Callback receiving tokens in source order without per-token allocation. */
	@FunctionalInterface
	public interface TokenConsumer {
		void accept(Kind kind, int start, int end, boolean unterminated);
	}

	/** Immutable token snapshot referencing spans into the source SQL. */
	public record Token(Kind kind, int start, int end, boolean unterminated) {

		/** Returns the token substring from {@code sql}. */
		public String text(final String sql) {
			return sql.substring(start, end);
		}

		/** Compares a {@link Kind#WORD} token against an uppercase ASCII keyword in place. */
		public boolean matchesKeyword(final CharSequence sql, final String upperAsciiKeyword) {
			return kind == Kind.WORD && SqlScanner.matchesAsciiIgnoreCase(sql, start, end, upperAsciiKeyword);
		}

		/** Whether this token is a single-character {@link Kind#SYMBOL} equal to {@code c}. */
		public boolean isSymbol(final CharSequence sql, final char c) {
			return kind == Kind.SYMBOL && end - start == 1 && sql.charAt(start) == c;
		}
	}

	/** Compact primitive-backed token buffer produced by {@link #scan(String, SqlLexicalSettings)}. */
	public static final class TokenBuffer {
		private static final Kind[] KINDS = Kind.values();
		private static final int UNTERMINATED_FLAG = 0x80;
		private static final int KIND_MASK = 0x7F;

		private final String sql;
		private byte[] kinds;
		private int[] starts;
		private int[] ends;
		private int size;

		TokenBuffer(final String sql, final int initialCapacity) {
			this.sql = sql;
			final int cap = Math.max(8, initialCapacity);
			this.kinds = new byte[cap];
			this.starts = new int[cap];
			this.ends = new int[cap];
		}

		void add(final Kind kind, final int start, final int end, final boolean unterminated) {
			if (size == kinds.length) {
				final int nextCap = kinds.length + (kinds.length >> 1) + 8;
				kinds = Arrays.copyOf(kinds, nextCap);
				starts = Arrays.copyOf(starts, nextCap);
				ends = Arrays.copyOf(ends, nextCap);
			}
			kinds[size] = (byte) (kind.ordinal() | (unterminated ? UNTERMINATED_FLAG : 0));
			starts[size] = start;
			ends[size] = end;
			size++;
		}

		public String sql() {
			return sql;
		}

		public int size() {
			return size;
		}

		public Kind kind(final int index) {
			return KINDS[kinds[index] & KIND_MASK];
		}

		public int start(final int index) {
			return starts[index];
		}

		public int end(final int index) {
			return ends[index];
		}

		public boolean isUnterminated(final int index) {
			return (kinds[index] & UNTERMINATED_FLAG) != 0;
		}

		public String text(final int index) {
			return sql.substring(starts[index], ends[index]);
		}

		public boolean matchesKeyword(final int index, final String upperAsciiKeyword) {
			return kind(index) == Kind.WORD
					&& SqlScanner.matchesAsciiIgnoreCase(sql, starts[index], ends[index], upperAsciiKeyword);
		}

		public boolean isSymbol(final int index, final char c) {
			return kind(index) == Kind.SYMBOL && ends[index] - starts[index] == 1 && sql.charAt(starts[index]) == c;
		}

		public Token get(final int index) {
			return new Token(kind(index), starts[index], ends[index], isUnterminated(index));
		}

		public List<Token> toList() {
			final List<Token> list = new ArrayList<>(size);
			for (int i = 0; i < size; i++) {
				list.add(get(i));
			}
			return list;
		}
	}

	private SqlScanner() {
	}

	/**
	 * Compares {@code sql[start..end)} against an uppercase ASCII string without
	 * allocating a substring.
	 */
	public static boolean matchesAsciiIgnoreCase(final CharSequence sql, final int start, final int end,
			final String upperAscii) {
		final int len = upperAscii.length();
		if (end - start != len) {
			return false;
		}
		for (int i = 0; i < len; i++) {
			char c = sql.charAt(start + i);
			if (c >= 'a' && c <= 'z') {
				c = (char) (c - ('a' - 'A'));
			}
			if (c != upperAscii.charAt(i)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Returns whether a {@link Kind#BLOCK_COMMENT} span is an opaque SQL comment
	 * (optimizer hint {@code /*+}, vendor executable comment {@code /*!},
	 * {@code /*M!}, {@code /*T!}, or documentation comment {@code /**}).
	 */
	public static boolean isOpaqueBlockComment(final CharSequence sql, final int start, final int end) {
		final int len = end - start;
		if (len < 4 || sql.charAt(start) != '/' || sql.charAt(start + 1) != '*') {
			return false;
		}
		final char third = sql.charAt(start + 2);
		if (third == '+' || third == '!' || third == '*') {
			return true;
		}
		return len >= 5 && (third == 'M' || third == 'T') && sql.charAt(start + 3) == '!';
	}

	/** Scans {@code sql} into a compact {@link TokenBuffer}. */
	public static TokenBuffer scan(final String sql, final SqlLexicalSettings settings) {
		Objects.requireNonNull(sql, "sql");
		final SqlLexicalSettings effective = settings != null ? settings : SqlLexicalSettings.standard();
		final TokenBuffer buffer = new TokenBuffer(sql, Math.min(4096, Math.max(16, sql.length() / 4)));
		scan(sql, effective, buffer::add);
		return buffer;
	}

	/**
	 * Scans {@code sql} in one forward pass, invoking {@code consumer} for every
	 * token without allocating per-token strings.
	 */
	public static void scan(final String sql, final SqlLexicalSettings settings, final TokenConsumer consumer) {
		Objects.requireNonNull(sql, "sql");
		Objects.requireNonNull(consumer, "consumer");
		final SqlLexicalSettings effective = settings != null ? settings : SqlLexicalSettings.standard();

		final boolean backslashEscapes = effective.isBackslashEscapes();
		final boolean doubleQuoteBackslashEscapes = effective.isDoubleQuoteBackslashEscapes();
		final boolean backtickBackslashEscapes = effective.isBacktickBackslashEscapes();
		final boolean dollarQuoted = effective.isDollarQuotedStrings();
		final boolean alternativeQuoting = effective.isAlternativeQuoting();
		final boolean bracketIds = effective.isBracketQuotedIdentifiers();
		final boolean backtickIds = effective.isBacktickQuotedIdentifiers();
		final boolean hashComments = effective.isHashLineComments();
		final boolean dashRequiresWhitespace = effective.isDashLineCommentRequiresWhitespace();
		final boolean nestedComments = effective.isNestedBlockComments();

		final int length = sql.length();
		int pos = 0;

		while (pos < length) {
			final int start = pos;
			final char c = sql.charAt(pos);
			switch (c) {
			case ' ':
			case '\t':
			case '\n':
			case '\r':
			case '\f':
			case '\u000B':
				pos = scanWhitespace(sql, pos + 1, length);
				consumer.accept(Kind.WHITESPACE, start, pos, false);
				break;

			case '-':
				if (pos + 1 < length && sql.charAt(pos + 1) == '-'
						&& (!dashRequiresWhitespace || pos + 2 == length || isWhitespaceChar(sql.charAt(pos + 2)))) {
					pos = scanLineComment(sql, pos + 2, length);
					consumer.accept(Kind.LINE_COMMENT, start, pos, false);
				} else {
					pos++;
					consumer.accept(Kind.SYMBOL, start, pos, false);
				}
				break;

			case '#':
				if (hashComments) {
					pos = scanLineComment(sql, pos + 1, length);
					consumer.accept(Kind.LINE_COMMENT, start, pos, false);
				} else {
					pos++;
					consumer.accept(Kind.SYMBOL, start, pos, false);
				}
				break;

			case '/':
				if (pos + 1 < length && sql.charAt(pos + 1) == '*') {
					final int end = scanBlockComment(sql, pos + 2, length, nestedComments);
					if (end < 0) {
						pos = length;
						consumer.accept(Kind.BLOCK_COMMENT, start, pos, true);
					} else {
						pos = end;
						consumer.accept(Kind.BLOCK_COMMENT, start, pos, false);
					}
				} else {
					pos++;
					consumer.accept(Kind.SYMBOL, start, pos, false);
				}
				break;

			case '\'': {
				final int end = scanQuoted(sql, pos + 1, length, '\'', backslashEscapes);
				if (end < 0) {
					pos = length;
					consumer.accept(Kind.STRING_LITERAL, start, pos, true);
				} else {
					pos = end;
					consumer.accept(Kind.STRING_LITERAL, start, pos, false);
				}
				break;
			}

			case '"': {
				final int end = scanQuoted(sql, pos + 1, length, '"', doubleQuoteBackslashEscapes);
				if (end < 0) {
					pos = length;
					consumer.accept(Kind.QUOTED_IDENTIFIER, start, pos, true);
				} else {
					pos = end;
					consumer.accept(Kind.QUOTED_IDENTIFIER, start, pos, false);
				}
				break;
			}

			case '`':
				if (backtickIds) {
					final int end = scanQuoted(sql, pos + 1, length, '`', backtickBackslashEscapes);
					if (end < 0) {
						pos = length;
						consumer.accept(Kind.QUOTED_IDENTIFIER, start, pos, true);
					} else {
						pos = end;
						consumer.accept(Kind.QUOTED_IDENTIFIER, start, pos, false);
					}
				} else {
					pos++;
					consumer.accept(Kind.SYMBOL, start, pos, false);
				}
				break;

			case '[':
				if (bracketIds) {
					final int end = scanQuoted(sql, pos + 1, length, ']', false);
					if (end < 0) {
						pos = length;
						consumer.accept(Kind.QUOTED_IDENTIFIER, start, pos, true);
					} else {
						pos = end;
						consumer.accept(Kind.QUOTED_IDENTIFIER, start, pos, false);
					}
				} else {
					pos++;
					consumer.accept(Kind.SYMBOL, start, pos, false);
				}
				break;

			case '$':
				if (dollarQuoted) {
					final int tagEnd = findDollarTagEnd(sql, pos, length);
					if (tagEnd >= 0) {
						final int end = findClosingDollarTag(sql, pos, tagEnd, length);
						if (end < 0) {
							pos = length;
							consumer.accept(Kind.STRING_LITERAL, start, pos, true);
						} else {
							pos = end;
							consumer.accept(Kind.STRING_LITERAL, start, pos, false);
						}
						break;
					}
				}
				pos = scanWord(sql, pos + 1, length);
				consumer.accept(Kind.WORD, start, pos, false);
				break;

			case 'E':
			case 'e':
				if (dollarQuoted && pos + 1 < length && sql.charAt(pos + 1) == '\'') {
					final int end = scanQuoted(sql, pos + 2, length, '\'', true);
					if (end < 0) {
						pos = length;
						consumer.accept(Kind.STRING_LITERAL, start, pos, true);
					} else {
						pos = end;
						consumer.accept(Kind.STRING_LITERAL, start, pos, false);
					}
				} else {
					pos = scanWord(sql, pos + 1, length);
					consumer.accept(Kind.WORD, start, pos, false);
				}
				break;

			case 'N':
			case 'n':
				if (pos + 1 < length && sql.charAt(pos + 1) == '\'') {
					final int end = scanQuoted(sql, pos + 2, length, '\'', backslashEscapes);
					if (end < 0) {
						pos = length;
						consumer.accept(Kind.STRING_LITERAL, start, pos, true);
					} else {
						pos = end;
						consumer.accept(Kind.STRING_LITERAL, start, pos, false);
					}
				} else if (alternativeQuoting && pos + 2 < length
						&& (sql.charAt(pos + 1) == 'q' || sql.charAt(pos + 1) == 'Q')
						&& sql.charAt(pos + 2) == '\'') {
					final int end = scanAlternativeQuoted(sql, pos + 3, length);
					if (end < 0) {
						pos = length;
						consumer.accept(Kind.STRING_LITERAL, start, pos, true);
					} else {
						pos = end;
						consumer.accept(Kind.STRING_LITERAL, start, pos, false);
					}
				} else {
					pos = scanWord(sql, pos + 1, length);
					consumer.accept(Kind.WORD, start, pos, false);
				}
				break;

			case 'X':
			case 'x':
			case 'B':
			case 'b':
				if (pos + 1 < length && sql.charAt(pos + 1) == '\'') {
					final int end = scanQuoted(sql, pos + 2, length, '\'', backslashEscapes);
					if (end < 0) {
						pos = length;
						consumer.accept(Kind.STRING_LITERAL, start, pos, true);
					} else {
						pos = end;
						consumer.accept(Kind.STRING_LITERAL, start, pos, false);
					}
				} else {
					pos = scanWord(sql, pos + 1, length);
					consumer.accept(Kind.WORD, start, pos, false);
				}
				break;

			case 'Q':
			case 'q':
				if (alternativeQuoting && pos + 1 < length && sql.charAt(pos + 1) == '\'') {
					final int end = scanAlternativeQuoted(sql, pos + 2, length);
					if (end < 0) {
						pos = length;
						consumer.accept(Kind.STRING_LITERAL, start, pos, true);
					} else {
						pos = end;
						consumer.accept(Kind.STRING_LITERAL, start, pos, false);
					}
				} else {
					pos = scanWord(sql, pos + 1, length);
					consumer.accept(Kind.WORD, start, pos, false);
				}
				break;

			case '0':
			case '1':
			case '2':
			case '3':
			case '4':
			case '5':
			case '6':
			case '7':
			case '8':
			case '9':
				pos = scanNumber(sql, pos, length);
				consumer.accept(Kind.NUMBER, start, pos, false);
				break;

			case '.':
				if (pos + 1 < length && isAsciiDigit(sql.charAt(pos + 1))) {
					pos = scanNumber(sql, pos, length);
					consumer.accept(Kind.NUMBER, start, pos, false);
				} else {
					pos++;
					consumer.accept(Kind.SYMBOL, start, pos, false);
				}
				break;

			case '(':
			case ')':
			case ',':
			case ';':
			case '+':
			case '*':
			case '=':
			case '<':
			case '>':
			case '!':
			case '?':
			case ':':
			case '|':
			case '&':
			case '%':
			case '^':
			case '~':
			case ']':
			case '{':
			case '}':
			case '\\':
				pos++;
				consumer.accept(Kind.SYMBOL, start, pos, false);
				break;

			default:
				if (isAsciiWordStart(c) || c == '_' || c == '@' || Character.isLetter(c)) {
					pos = scanWord(sql, pos + 1, length);
					consumer.accept(Kind.WORD, start, pos, false);
				} else if (Character.isDigit(c)) {
					pos = scanNumber(sql, pos, length);
					consumer.accept(Kind.NUMBER, start, pos, false);
				} else if (Character.isWhitespace(c)) {
					pos = scanWhitespace(sql, pos + 1, length);
					consumer.accept(Kind.WHITESPACE, start, pos, false);
				} else {
					pos++;
					consumer.accept(Kind.SYMBOL, start, pos, false);
				}
				break;
			}
		}
	}

	private static int scanWhitespace(final String sql, int pos, final int length) {
		while (pos < length) {
			final char c = sql.charAt(pos);
			if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000B'
					|| (c > 0x7F && Character.isWhitespace(c))) {
				pos++;
			} else {
				break;
			}
		}
		return pos;
	}

	private static int scanLineComment(final String sql, int pos, final int length) {
		while (pos < length) {
			final char c = sql.charAt(pos);
			if (c == '\n' || c == '\r') {
				break;
			}
			pos++;
		}
		return pos;
	}

	/**
	 * Scans a block comment starting right after the opening {@code /*}.
	 * Returns the exclusive end offset, or {@code -1} if unterminated.
	 */
	private static int scanBlockComment(final String sql, int pos, final int length, final boolean nested) {
		if (!nested) {
			final int end = sql.indexOf("*/", pos);
			return end < 0 ? -1 : end + 2;
		}
		int depth = 1;
		while (pos < length) {
			final char c = sql.charAt(pos);
			if (c == '/' && pos + 1 < length && sql.charAt(pos + 1) == '*') {
				depth++;
				pos += 2;
			} else if (c == '*' && pos + 1 < length && sql.charAt(pos + 1) == '/') {
				depth--;
				pos += 2;
				if (depth == 0) {
					return pos;
				}
			} else {
				pos++;
			}
		}
		return -1;
	}

	/**
	 * Scans a quoted string or identifier starting right after the opening quote.
	 * Returns the exclusive end offset, or {@code -1} if unterminated.
	 */
	private static int scanQuoted(final String sql, int pos, final int length, final char close,
			final boolean backslashEscapes) {
		while (pos < length) {
			final char c = sql.charAt(pos);
			if (backslashEscapes && c == '\\') {
				pos += 2;
				continue;
			}
			if (c == close) {
				if (pos + 1 < length && sql.charAt(pos + 1) == close) {
					pos += 2;
					continue;
				}
				return pos + 1;
			}
			pos++;
		}
		return -1;
	}

	/**
	 * Scans Oracle {@code q'X...X'} starting at the delimiter character {@code X}.
	 * Returns the exclusive end offset, or {@code -1} if unterminated.
	 */
	private static int scanAlternativeQuoted(final String sql, final int delimiterPos, final int length) {
		if (delimiterPos >= length) {
			return -1;
		}
		final char open = sql.charAt(delimiterPos);
		final char close = switch (open) {
		case '[' -> ']';
		case '{' -> '}';
		case '(' -> ')';
		case '<' -> '>';
		default -> open;
		};
		int pos = delimiterPos + 1;
		while (pos < length) {
			final int closePos = sql.indexOf(close, pos);
			if (closePos < 0 || closePos + 1 >= length) {
				return -1;
			}
			if (sql.charAt(closePos + 1) == '\'') {
				return closePos + 2;
			}
			pos = closePos + 1;
		}
		return -1;
	}

	/**
	 * Returns the exclusive end index of a dollar-quote opening tag {@code $tag$}
	 * starting at {@code start}, or {@code -1} if not a valid tag.
	 */
	private static int findDollarTagEnd(final String sql, final int start, final int length) {
		int index = start + 1;
		if (index < length && isAsciiDigit(sql.charAt(index))) {
			// Positional parameter such as $1.
			return -1;
		}
		while (index < length) {
			final char c = sql.charAt(index);
			if (c == '$') {
				return index + 1;
			}
			if (isAsciiWordPart(c) || (c > 0x7F && Character.isLetterOrDigit(c))) {
				index++;
			} else {
				return -1;
			}
		}
		return -1;
	}

	/**
	 * Finds the matching closing dollar tag {@code sql[tagStart..tagEnd)} starting
	 * at {@code tagEnd} without allocating a tag string.
	 */
	private static int findClosingDollarTag(final String sql, final int tagStart, final int tagEnd, final int length) {
		final int tagLen = tagEnd - tagStart;
		int search = tagEnd;
		while (search <= length - tagLen) {
			final int next = sql.indexOf('$', search);
			if (next < 0 || next > length - tagLen) {
				return -1;
			}
			if (sql.regionMatches(next, sql, tagStart, tagLen)) {
				return next + tagLen;
			}
			search = next + 1;
		}
		return -1;
	}

	private static int scanNumber(final String sql, int pos, final int length) {
		final int start = pos;
		if (sql.charAt(pos) == '0' && pos + 1 < length && (sql.charAt(pos + 1) == 'x' || sql.charAt(pos + 1) == 'X')) {
			pos += 2;
			while (pos < length) {
				final char c = sql.charAt(pos);
				if (isHexDigit(c)) {
					pos++;
				} else if (c == '_' && pos > start + 2 && isHexDigit(sql.charAt(pos - 1))
						&& pos + 1 < length && isHexDigit(sql.charAt(pos + 1))) {
					pos++;
				} else {
					break;
				}
			}
			return pos;
		}
		while (pos < length) {
			final char c = sql.charAt(pos);
			if (isAsciiDigit(c) || c == '.') {
				pos++;
			} else if (c == '_' && pos > start && isAsciiDigit(sql.charAt(pos - 1))
					&& pos + 1 < length && isAsciiDigit(sql.charAt(pos + 1))) {
				pos++;
			} else if ((c == 'e' || c == 'E') && pos + 1 < length) {
				final char next = sql.charAt(pos + 1);
				if ((next == '+' || next == '-') && pos + 2 < length && isAsciiDigit(sql.charAt(pos + 2))) {
					pos += 3;
				} else if (isAsciiDigit(next)) {
					pos += 2;
				} else {
					pos++;
				}
			} else if (isAsciiWordStart(c) || (c > 0x7F && Character.isLetterOrDigit(c))) {
				pos++;
			} else {
				break;
			}
		}
		return pos;
	}

	private static boolean isWhitespaceChar(final char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000B'
				|| (c > 0x7F && Character.isWhitespace(c));
	}

	private static boolean isHexDigit(final char c) {
		return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
	}

	private static int scanWord(final String sql, int pos, final int length) {
		while (pos < length) {
			final char c = sql.charAt(pos);
			if (isAsciiWordPart(c) || c == '$' || c == '#' || c == '@'
					|| (c > 0x7F && Character.isLetterOrDigit(c))) {
				pos++;
			} else {
				break;
			}
		}
		return pos;
	}

	private static boolean isAsciiDigit(final char c) {
		return c >= '0' && c <= '9';
	}

	private static boolean isAsciiWordStart(final char c) {
		return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
	}

	private static boolean isAsciiWordPart(final char c) {
		return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
	}
}
