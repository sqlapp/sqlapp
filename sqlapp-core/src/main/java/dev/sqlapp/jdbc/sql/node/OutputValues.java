/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package dev.sqlapp.jdbc.sql.node;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.exceptions.SqlSecurityException;
import dev.sqlapp.jdbc.sql.SqlLexicalSettings;
import dev.sqlapp.jdbc.sql.SqlScanner;
import dev.sqlapp.jdbc.sql.SqlScanner.Kind;
import dev.sqlapp.jdbc.sql.SqlScanner.TokenBuffer;

/**
 * Writes a value as SQL text in one {@link OutputMode}. A value that the mode
 * does not allow is refused; characters are never removed from it.
 */
final class OutputValues {

	private static final Pattern TIME_TEXT = Pattern.compile("(\\d{2}:\\d{2}:\\d{2})(?:\\.(\\d+))?");

	private OutputValues() {
	}

	static String toSql(final OutputMode mode, final Object value, final Dialect dialect, final String matchText) {
		return switch (mode) {
		case IDENTIFIER -> toIdentifier(value, dialect, matchText);
		case LITERAL -> toLiteral(value, dialect, matchText);
		case ORDER_BY -> toOrderBy(value, dialect, matchText);
		case RAW -> toRaw(value, matchText);
		};
	}

	private static String toIdentifier(final Object value, final Dialect dialect, final String matchText) {
		final String text = requireText(value, matchText);
		if (text.isEmpty()) {
			throw refused(matchText, "an empty identifier", null);
		}
		if (text.indexOf('\0') >= 0) {
			throw refused(matchText, "a NUL character", null);
		}
		return dialect == null ? "\"" + text.replace("\"", "\"\"") + "\"" : dialect.quoteIdentifier(text);
	}

	private static String toRaw(final Object value, final String matchText) {
		if (value instanceof BigDecimal decimal) {
			return decimal.toPlainString();
		}
		if (value instanceof Number || value instanceof Boolean) {
			return value.toString();
		}
		return requireText(value, matchText);
	}

	private static String requireText(final Object value, final String matchText) {
		if (value == null) {
			throw refused(matchText, "null", null);
		}
		if (value instanceof CharSequence || value instanceof Character) {
			return value.toString();
		}
		throw refused(matchText, "a value of type " + value.getClass().getName(), null);
	}

	private static String toLiteral(final Object value, final Dialect dialect, final String matchText) {
		if (value == null) {
			return "NULL";
		}
		if (value instanceof CharSequence || value instanceof Character) {
			return toStringLiteral(value.toString(), dialect, matchText);
		}
		if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
				|| value instanceof BigInteger) {
			return value.toString();
		}
		if (value instanceof BigDecimal decimal) {
			return decimal.toPlainString();
		}
		if (value instanceof Double || value instanceof Float) {
			if (!Double.isFinite(((Number) value).doubleValue())) {
				throw refusedLiteral(matchText, value.toString(), null);
			}
			return value.toString();
		}
		if (value instanceof Boolean bool) {
			return toBooleanLiteral(bool, dialect, matchText);
		}
		if (value instanceof java.sql.Date date) {
			return toTemporalLiteral(date.toLocalDate(), dialect, matchText);
		}
		if (value instanceof java.sql.Time time) {
			return toTemporalLiteral(time.toLocalTime(), dialect, matchText);
		}
		if (value instanceof java.sql.Timestamp timestamp) {
			return toTemporalLiteral(timestamp.toLocalDateTime(), dialect, matchText);
		}
		if (value instanceof LocalDate || value instanceof LocalTime || value instanceof LocalDateTime) {
			return toTemporalLiteral(value, dialect, matchText);
		}
		throw refusedLiteral(matchText, "a value of type " + value.getClass().getName(), null);
	}

	private static String toStringLiteral(final String text, final Dialect dialect, final String matchText) {
		if (dialect == null) {
			if (text.indexOf('\\') >= 0 || text.indexOf('\0') >= 0) {
				throw refusedLiteral(matchText, "a backslash or NUL character without a dialect", null);
			}
			return "'" + text.replace("'", "''") + "'";
		}
		try {
			return dialect.toStringLiteral(text);
		} catch (final IllegalArgumentException e) {
			throw refusedLiteral(matchText, "this text (" + e.getMessage() + ")", e);
		}
	}

	private static String toBooleanLiteral(final boolean value, final Dialect dialect, final String matchText) {
		if (dialect == null) {
			return value ? "TRUE" : "FALSE";
		}
		final DbDataType<?> type = dialect.getDbDataType(column(dialect, DataType.BOOLEAN));
		final DataType dataType = type == null ? null : type.getDataType();
		if (dataType == DataType.BIT || dataType != null && dataType.isNumeric()
				|| type != null && "BIT".equalsIgnoreCase(type.getTypeName())) {
			return value ? "1" : "0";
		}
		if (dataType == DataType.BOOLEAN) {
			// The FALSE of the dialect shows how it spells both values.
			final String no = type.getDefaultValueLiteral();
			if ("FALSE".equalsIgnoreCase(no)) {
				return value ? "TRUE" : "FALSE";
			}
			if ("'f'".equalsIgnoreCase(no)) {
				return value ? "'t'" : "'f'";
			}
			if ("0".equals(no)) {
				return value ? "1" : "0";
			}
		}
		throw refusedLiteral(matchText, "a boolean for " + dialect.getProductName(), null);
	}

	/**
	 * Uses the SQL generation of the dialect and accepts its text only when it is
	 * quoted and still holds the whole value.
	 */
	private static String toTemporalLiteral(final Object value, final Dialect dialect, final String matchText) {
		final String what = "a value of type " + value.getClass().getName();
		if (dialect == null) {
			throw refusedLiteral(matchText, what + " without a dialect", null);
		}
		final DataType dataType = value instanceof LocalDate ? DataType.DATE
				: value instanceof LocalTime ? DataType.TIME : DataType.TIMESTAMP;
		String text;
		try {
			final Column column = column(dialect, dataType);
			text = dialect.getDbDataType(column) == null ? null : dialect.getSqlValueDefinition(column, value);
		} catch (final RuntimeException e) {
			throw refusedLiteral(matchText, what + " for " + dialect.getProductName(), e);
		}
		if (text != null && value instanceof LocalDate && text.equals("{ts '" + value + "'}")) {
			// A JDBC timestamp escape needs a time; a date has its own escape.
			text = "{d '" + value + "'}";
		}
		if (text == null || text.indexOf('\'') < 0 && text.indexOf('#') < 0 || !holds(text, value)) {
			throw refusedLiteral(matchText, what + " for " + dialect.getProductName(), null);
		}
		return text;
	}

	private static boolean holds(final String text, final Object value) {
		final LocalDate date = value instanceof LocalDateTime dateTime ? dateTime.toLocalDate()
				: value instanceof LocalDate localDate ? localDate : null;
		if (date != null && !text.contains(date.toString())) {
			return false;
		}
		final LocalTime time = value instanceof LocalDateTime dateTime ? dateTime.toLocalTime()
				: value instanceof LocalTime localTime ? localTime : LocalTime.MIDNIGHT;
		final Matcher matcher = TIME_TEXT.matcher(text);
		if (!matcher.find()) {
			return value instanceof LocalDate;
		}
		final String fraction = matcher.group(2) == null ? "" : matcher.group(2).replaceAll("0+$", "");
		return matcher.group(1).equals(time.format(DateTimeFormatter.ofPattern("HH:mm:ss")))
				&& fraction.equals(String.format(java.util.Locale.ROOT, "%09d", time.getNano()).replaceAll("0+$", ""));
	}

	private static Column column(final Dialect dialect, final DataType dataType) {
		final Column column = new Column("value");
		column.setDialect(dialect);
		column.setDataType(dataType);
		return column;
	}

	private static String toOrderBy(final Object value, final Dialect dialect, final String matchText) {
		final String text = requireText(value, matchText);
		final TokenBuffer tokens = SqlScanner.scan(text,
				dialect == null ? SqlLexicalSettings.standard() : dialect.getSqlLexicalSettings());
		final int start = skipWhitespace(tokens, 0, false);
		final int end = findOrderByEnd(tokens, start, false);
		if (end < 0 || skipWhitespace(tokens, end, false) != tokens.size()) {
			throw refused(matchText, "'" + text + "'",
					"Use column names separated by commas, each with optional ASC or DESC and NULLS FIRST or NULLS LAST");
		}
		return text;
	}

	/**
	 * Reads identifier paths with optional sort directions, separated by commas.
	 *
	 * @param sameLine whether the list must stay on one line
	 * @return the index after the last token of the list, or -1 if there is no list
	 */
	static int findOrderByEnd(final TokenBuffer tokens, final int start, final boolean sameLine) {
		int index = start;
		while (true) {
			int end = findPathEnd(tokens, index);
			if (end < 0) {
				return -1;
			}
			int next = skipWhitespace(tokens, end, sameLine);
			if (isKeyword(tokens, next, "ASC") || isKeyword(tokens, next, "DESC")) {
				end = next + 1;
				next = skipWhitespace(tokens, end, sameLine);
			}
			if (isKeyword(tokens, next, "NULLS")) {
				final int position = skipWhitespace(tokens, next + 1, sameLine);
				if (!isKeyword(tokens, position, "FIRST") && !isKeyword(tokens, position, "LAST")) {
					return -1;
				}
				end = position + 1;
				next = skipWhitespace(tokens, end, sameLine);
			}
			if (next >= tokens.size() || !tokens.isSymbol(next, ',')) {
				return end;
			}
			index = skipWhitespace(tokens, next + 1, sameLine);
		}
	}

	/** @return the index after {@code part(.part)*}, or -1 */
	static int findPathEnd(final TokenBuffer tokens, final int start) {
		int index = start;
		while (isIdentifier(tokens, index)) {
			index++;
			if (index >= tokens.size() || !tokens.isSymbol(index, '.')) {
				return index;
			}
			index++;
		}
		return -1;
	}

	static boolean isIdentifier(final TokenBuffer tokens, final int index) {
		return index < tokens.size() && !tokens.isUnterminated(index)
				&& (tokens.kind(index) == Kind.WORD || tokens.kind(index) == Kind.QUOTED_IDENTIFIER);
	}

	private static boolean isKeyword(final TokenBuffer tokens, final int index, final String keyword) {
		return index < tokens.size() && tokens.matchesKeyword(index, keyword);
	}

	private static int skipWhitespace(final TokenBuffer tokens, final int start, final boolean sameLine) {
		int index = start;
		while (index < tokens.size() && tokens.kind(index) == Kind.WHITESPACE) {
			if (sameLine) {
				final String text = tokens.text(index);
				if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
					return index;
				}
			}
			index++;
		}
		return index;
	}

	private static SqlSecurityException refusedLiteral(final String matchText, final String what,
			final Throwable cause) {
		final SqlSecurityException exception = refused(matchText, what, "Use a bind variable");
		if (cause != null) {
			exception.initCause(cause);
		}
		return exception;
	}

	private static SqlSecurityException refused(final String matchText, final String what, final String guidance) {
		return new SqlSecurityException(
				matchText + " does not accept " + what + "." + (guidance == null ? "" : " " + guidance + "."));
	}
}
