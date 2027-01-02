/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks SQL string, binary and numeric literals and removes comments while
 * preserving identifiers and parameter names. Fails closed (returns
 * {@link Result#notMaskable()}) whenever lexical boundaries are ambiguous or
 * unclosed so that no literal can leak into reports, logs or error messages.
 */
public final class SqlLiteralMasker {

	private static final Pattern DOLLAR_TAG = Pattern.compile("\\$(?:[\\p{L}_][\\p{L}\\p{N}_]*)?\\$");
	private static final Pattern PG_POSITIONAL_PARAM = Pattern.compile("(?<![\\p{L}\\p{N}_$])\\$[0-9]+(?![\\p{L}\\p{N}_$])");
	private static final Pattern PLACEHOLDER_LIST = Pattern.compile("\\(\\s*\\?(?:\\s*,\\s*\\?)+\\s*\\)");
	private static final Pattern WHITESPACE = Pattern.compile("\\s+");

	/**
	 * Dialect-specific quoting options for masking.
	 *
	 * @param nestedBlockComments             whether {@code /* ... * /} nests
	 * @param dollarQuotes                    whether PostgreSQL {@code $tag$...$tag$}
	 *                                        dollar-quoted strings are supported
	 * @param bracketIdentifiers              whether SQL Server {@code [...]}
	 *                                        bracket identifiers are supported
	 * @param rejectBackslashInStandardString whether a backslash inside an ordinary
	 *                                        {@code '...'} literal makes the text
	 *                                        not maskable (PostgreSQL, where
	 *                                        meaning depends on
	 *                                        {@code standard_conforming_strings})
	 * @param doubleQuoteIsIdentifier         whether {@code "..."} is an identifier
	 *                                        (kept) rather than a string literal
	 *                                        (masked to {@code ?})
	 * @param backtickIdentifiers             whether MySQL {@code `...`}
	 *                                        identifiers are supported
	 * @param alternativeQuotes               whether Oracle {@code q'[...]'} strings
	 *                                        and {@code #} in identifiers are
	 *                                        supported
	 */
	public record Options(boolean nestedBlockComments, boolean dollarQuotes, boolean bracketIdentifiers,
			boolean rejectBackslashInStandardString, boolean doubleQuoteIsIdentifier,
			boolean backtickIdentifiers, boolean alternativeQuotes) {

		/** Quoting without the forms of MySQL and Oracle. */
		public Options(boolean nestedBlockComments, boolean dollarQuotes, boolean bracketIdentifiers,
				boolean rejectBackslashInStandardString, boolean doubleQuoteIsIdentifier) {
			this(nestedBlockComments, dollarQuotes, bracketIdentifiers, rejectBackslashInStandardString,
					doubleQuoteIsIdentifier, false, false);
		}

		/** PostgreSQL quoting rules. */
		public static final Options POSTGRES = new Options(true, true, false, true, true);

		/** SQL Server with {@code QUOTED_IDENTIFIER ON} proven by context settings. */
		public static final Options SQL_SERVER_QUOTED_IDENTIFIER_ON = new Options(true, false, true, false, true);

		/**
		 * SQL Server when {@code QUOTED_IDENTIFIER} is OFF or unknown: double-quoted
		 * text is masked as a literal.
		 */
		public static final Options SQL_SERVER_QUOTED_IDENTIFIER_OFF_OR_UNKNOWN = new Options(true, false, true, false,
				false);

		/**
		 * {@code DIGEST_TEXT} of MySQL and MariaDB, where identifiers are in backticks
		 * for any SQL mode, or are bare keywords. MySQL does not double a backtick inside a
		 * name, so such a name usually leaves an unclosed identifier, and the text is not
		 * maskable.
		 */
		public static final Options MYSQL_DIGEST = new Options(false, false, false, true, false, true, false);

		/** Oracle, where a backslash has no special meaning. */
		public static final Options ORACLE = new Options(false, false, false, false, true, false, true);

		/** Db2, where block comments nest and {@code #} is part of identifiers. */
		public static final Options DB2 = new Options(true, false, false, false, true, false, true);

		/** SAP HANA, where block comments do not nest and {@code #} is part of identifiers. */
		public static final Options SAP_HANA = new Options(false, false, false, false, true, false, true);

		/** openGauss: PostgreSQL, and the backticks of MySQL-compatible databases. */
		public static final Options OPENGAUSS = new Options(true, true, false, true, true, true, false);

		/** H2: {@code $$} strings, nested comments and the backticks of the MySQL modes. */
		public static final Options H2 = new Options(true, true, false, false, true, true, false);

		/** openGauss with a MySQL-compatible database, where double quotes can enclose a string. */
		public static final Options OPENGAUSS_B = new Options(true, true, false, true, false, true, false);
	}

	/**
	 * Masking result.
	 *
	 * @param maskable    {@code true} when all literals and comments were safely
	 *                    masked
	 * @param maskedText  masked SQL text when {@code maskable}, otherwise
	 *                    {@code null}
	 * @param fingerprint SHA-256 hex fingerprint of the normalized masked text, or
	 *                    {@code null} when not maskable
	 */
	public record Result(boolean maskable, String maskedText, String fingerprint) {
		private static final Result NOT_MASKABLE = new Result(false, null, null);

		public static Result notMaskable() {
			return NOT_MASKABLE;
		}
	}

	private SqlLiteralMasker() {
	}

	/**
	 * Masks literals and removes comments from {@code sql}.
	 *
	 * @param sql     raw SQL text
	 * @param options dialect quoting options
	 * @return masking result; {@link Result#notMaskable()} if masking is uncertain
	 */
	public static Result mask(String sql, Options options) {
		Objects.requireNonNull(options, "options");
		if (sql == null) {
			return Result.notMaskable();
		}
		StringBuilder out = new StringBuilder(sql.length());
		int len = sql.length();
		int i = 0;
		while (i < len) {
			char c = sql.charAt(i);

			// Line comment: -- ...
			if (c == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
				i += 2;
				while (i < len && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
					i++;
				}
				out.append(' ');
				continue;
			}

			// Block comment: /* ... */
			if (c == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
				int depth = 1;
				i += 2;
				while (i < len && depth > 0) {
					if (options.nestedBlockComments() && sql.charAt(i) == '/' && i + 1 < len
							&& sql.charAt(i + 1) == '*') {
						depth++;
						i += 2;
					} else if (sql.charAt(i) == '*' && i + 1 < len && sql.charAt(i + 1) == '/') {
						depth--;
						i += 2;
					} else {
						i++;
					}
				}
				if (depth != 0) {
					return Result.notMaskable();
				}
				out.append(' ');
				continue;
			}

			// PostgreSQL dollar-quoted string: $tag$...$tag$
			if (options.dollarQuotes() && c == '$') {
				// Positional parameter ($1, $2, ...)
				if (i + 1 < len && isAsciiDigit(sql.charAt(i + 1))) {
					int start = i;
					i += 2;
					while (i < len && isAsciiDigit(sql.charAt(i))) {
						i++;
					}
					out.append(sql, start, i);
					continue;
				}
				Matcher tag = DOLLAR_TAG.matcher(sql).region(i, len);
				if (tag.lookingAt()) {
					String delim = tag.group();
					int end = sql.indexOf(delim, tag.end());
					if (end < 0) {
						return Result.notMaskable();
					}
					out.append('?');
					i = end + delim.length();
					continue;
				}
			}

			// SQL Server bracket identifier: [...]
			if (options.bracketIdentifiers() && c == '[') {
				int end = findBracketEnd(sql, i);
				if (end < 0) {
					return Result.notMaskable();
				}
				out.append(sql, i, end);
				i = end;
				continue;
			}

			// MySQL backtick identifier: `...`
			if (options.backtickIdentifiers() && c == '`') {
				int end = findDoubledQuoteEnd(sql, i, '`', false, false);
				if (end < 0) {
					return Result.notMaskable();
				}
				out.append(sql, i, end);
				i = end;
				continue;
			}

			// Double-quoted identifier or string literal
			if (c == '"') {
				int end = findDoubledQuoteEnd(sql, i, '"', false, false);
				if (end < 0) {
					return Result.notMaskable();
				}
				if (options.doubleQuoteIsIdentifier()) {
					out.append(sql, i, end);
				} else {
					out.append('?');
				}
				i = end;
				continue;
			}

			// Ordinary single-quoted string literal
			if (c == '\'') {
				int end = findDoubledQuoteEnd(sql, i, '\'', false, options.rejectBackslashInStandardString());
				if (end < 0) {
					return Result.notMaskable();
				}
				out.append('?');
				i = end;
				continue;
			}

			// PostgreSQL Unicode string / identifier: U&'...' or U&"..."
			if (options.dollarQuotes() && (c == 'U' || c == 'u') && i + 2 < len && sql.charAt(i + 1) == '&') {
				char next = sql.charAt(i + 2);
				if (next == '\'') {
					int end = findDoubledQuoteEnd(sql, i + 2, '\'', false, false);
					if (end < 0) {
						return Result.notMaskable();
					}
					out.append('?');
					i = end;
					continue;
				}
				if (next == '"') {
					int end = findDoubledQuoteEnd(sql, i + 2, '"', false, false);
					if (end < 0) {
						return Result.notMaskable();
					}
					out.append(sql, i, end);
					i = end;
					continue;
				}
			}

			// Oracle alternative quoting: q'[...]', nq'!...!'
			if (options.alternativeQuotes()) {
				int quote = alternativeQuoteStart(sql, i);
				if (quote > 0) {
					int end = quote + 1 < len
							? sql.indexOf(closingDelimiter(sql.charAt(quote + 1)) + "'", quote + 2)
							: -1;
					if (end < 0) {
						return Result.notMaskable();
					}
					out.append('?');
					i = end + 2;
					continue;
				}
			}

			// Prefixed string literals: E'...', N'...', B'...', X'...'
			if (i + 1 < len && sql.charAt(i + 1) == '\'' && isStringPrefix(c, options)) {
				boolean backslashEscapes = options.dollarQuotes() && (c == 'E' || c == 'e');
				int end = findDoubledQuoteEnd(sql, i + 1, '\'', backslashEscapes, false);
				if (end < 0) {
					return Result.notMaskable();
				}
				out.append('?');
				i = end;
				continue;
			}

			// Parameters: @name, @1, @@name (SQL Server)
			if (c == '@' && i + 1 < len && (sql.charAt(i + 1) == '@' || isIdentifierStart(sql.charAt(i + 1))
					|| isAsciiDigit(sql.charAt(i + 1)))) {
				int start = i;
				i++;
				if (i < len && sql.charAt(i) == '@') {
					i++;
				}
				while (i < len && isIdentifierPart(sql.charAt(i))) {
					i++;
				}
				out.append(sql, start, i);
				continue;
			}

			// Identifiers and keywords (must be scanned whole so digits inside them are not
			// masked)
			if (isIdentifierStart(c)) {
				int start = i;
				i++;
				while (i < len && (isIdentifierPart(sql.charAt(i))
						|| (options.alternativeQuotes() && sql.charAt(i) == '#'))) {
					i++;
				}
				out.append(sql, start, i);
				continue;
			}

			// Hex / binary / octal literals: 0x..., 0b..., 0o...
			if (c == '0' && i + 2 < len) {
				char prefix = sql.charAt(i + 1);
				if ((prefix == 'x' || prefix == 'X')
						&& (isHexDigit(sql.charAt(i + 2))
								|| (options.bracketIdentifiers() && lineContinuationLength(sql, i + 2) > 0))) {
					i += 2;
					while (i < len) {
						char ch = sql.charAt(i);
						if (isHexDigit(ch) || ch == '_') {
							i++;
						} else if (options.bracketIdentifiers()) {
							int cont = lineContinuationLength(sql, i);
							if (cont > 0) {
								i += cont;
							} else {
								break;
							}
						} else {
							break;
						}
					}
					out.append('?');
					continue;
				}
				if (options.dollarQuotes() && (prefix == 'b' || prefix == 'B')
						&& (sql.charAt(i + 2) == '0' || sql.charAt(i + 2) == '1')) {
					i += 2;
					while (i < len && (sql.charAt(i) == '0' || sql.charAt(i) == '1' || sql.charAt(i) == '_')) {
						i++;
					}
					out.append('?');
					continue;
				}
				if (options.dollarQuotes() && (prefix == 'o' || prefix == 'O')
						&& sql.charAt(i + 2) >= '0' && sql.charAt(i + 2) <= '7') {
					i += 2;
					while (i < len && ((sql.charAt(i) >= '0' && sql.charAt(i) <= '7') || sql.charAt(i) == '_')) {
						i++;
					}
					out.append('?');
					continue;
				}
			}

			// Numeric literals: 123, 123.45, .45, 1e-5, 1_000
			if (isAsciiDigit(c) || (c == '.' && i + 1 < len && isAsciiDigit(sql.charAt(i + 1)))) {
				i = scanNumber(sql, i);
				out.append('?');
				continue;
			}

			out.append(c);
			i++;
		}
		String masked = out.toString();
		return new Result(true, masked, fingerprint(masked));
	}

	/**
	 * Calculates the SHA-256 hex fingerprint from already-masked SQL text.
	 *
	 * @param maskedText masked SQL text
	 * @return lowercase 64-character SHA-256 hex digest
	 */
	public static String fingerprint(String maskedText) {
		Objects.requireNonNull(maskedText, "maskedText");
		String normalized = WHITESPACE.matcher(maskedText.trim()).replaceAll(" ");
		normalized = PG_POSITIONAL_PARAM.matcher(normalized).replaceAll("?");
		normalized = PLACEHOLDER_LIST.matcher(normalized).replaceAll("(?)");
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest.digest(normalized.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(hash);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 algorithm not available", e);
		}
	}

	/** @return position of the quote of {@code q'} or {@code nq'} at {@code pos}, or {@code -1} */
	private static int alternativeQuoteStart(String sql, int pos) {
		int q = sql.charAt(pos) == 'n' || sql.charAt(pos) == 'N' ? pos + 1 : pos;
		return q + 1 < sql.length() && (sql.charAt(q) == 'q' || sql.charAt(q) == 'Q') && sql.charAt(q + 1) == '\''
				? q + 1
				: -1;
	}

	private static char closingDelimiter(char opening) {
		return switch (opening) {
		case '[' -> ']';
		case '{' -> '}';
		case '(' -> ')';
		case '<' -> '>';
		default -> opening;
		};
	}

	private static boolean isStringPrefix(char c, Options options) {
		return switch (c) {
		case 'N', 'n', 'B', 'b', 'X', 'x' -> true;
		case 'E', 'e' -> options.dollarQuotes();
		default -> false;
		};
	}

	private static int findDoubledQuoteEnd(String sql, int start, char quote, boolean backslashEscapes,
			boolean rejectBackslash) {
		int len = sql.length();
		for (int i = start + 1; i < len; i++) {
			char c = sql.charAt(i);
			if (c == '\\') {
				if (rejectBackslash) {
					return -1;
				}
				if (backslashEscapes) {
					i++;
					if (i >= len) {
						return -1;
					}
					continue;
				}
			}
			if (c == quote) {
				if (i + 1 < len && sql.charAt(i + 1) == quote) {
					i++;
				} else {
					return i + 1;
				}
			}
		}
		return -1;
	}

	private static int findBracketEnd(String sql, int start) {
		int len = sql.length();
		for (int i = start + 1; i < len; i++) {
			if (sql.charAt(i) == ']') {
				if (i + 1 < len && sql.charAt(i + 1) == ']') {
					i++;
				} else {
					return i + 1;
				}
			}
		}
		return -1;
	}

	private static int scanNumber(String sql, int start) {
		int len = sql.length();
		int i = start;
		boolean sawDot = false;
		if (sql.charAt(i) == '.') {
			sawDot = true;
			i++;
		}
		while (i < len && (isAsciiDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
			i++;
		}
		if (!sawDot && i < len && sql.charAt(i) == '.') {
			// Avoid consuming range operator '..'
			if (i + 1 >= len || sql.charAt(i + 1) != '.') {
				i++;
				while (i < len && (isAsciiDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
					i++;
				}
			}
		}
		if (i < len && (sql.charAt(i) == 'e' || sql.charAt(i) == 'E')) {
			int expStart = i + 1;
			if (expStart < len && (sql.charAt(expStart) == '+' || sql.charAt(expStart) == '-')) {
				expStart++;
			}
			if (expStart < len && isAsciiDigit(sql.charAt(expStart))) {
				i = expStart + 1;
				while (i < len && (isAsciiDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
					i++;
				}
			}
		}
		return i;
	}

	private static boolean isAsciiDigit(char c) {
		return c >= '0' && c <= '9';
	}

	private static boolean isHexDigit(char c) {
		return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
	}

	/**
	 * Returns the length of a T-SQL backslash line continuation ({@code \<CR><LF>},
	 * {@code \<LF>} or {@code \<CR>}) at {@code pos}, or {@code 0} when none is
	 * present.
	 */
	private static int lineContinuationLength(String sql, int pos) {
		int len = sql.length();
		if (pos >= len || sql.charAt(pos) != '\\' || pos + 1 >= len) {
			return 0;
		}
		char next = sql.charAt(pos + 1);
		if (next == '\n') {
			return 2;
		}
		if (next == '\r') {
			return (pos + 2 < len && sql.charAt(pos + 2) == '\n') ? 3 : 2;
		}
		return 0;
	}

	private static boolean isIdentifierStart(char c) {
		return Character.isLetter(c) || c == '_';
	}

	private static boolean isIdentifierPart(char c) {
		return Character.isLetterOrDigit(c) || c == '_' || c == '$';
	}
}
