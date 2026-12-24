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

package dev.sqlapp.data.db.dialect;

import java.util.Objects;

import dev.sqlapp.data.converter.ConvertObject;
import dev.sqlapp.data.converter.Formatter;
import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.schemas.Column;

/**
 * SQL literal rules of a dialect: string literals and the literal of a column
 * value.
 * <p>
 * A dialect creates its rules in {@link Dialect#createLiteralSyntax()}. The
 * common case only states how the database treats a backslash in a string
 * literal; a dialect with other escapes or with type-specific value literals
 * subclasses this class.
 * </p>
 */
public class LiteralSyntax {

	/**
	 * How a database treats a backslash inside {@code '...'}.
	 */
	public enum Backslash {
		/**
		 * Not known, because it depends on the database or connection settings:
		 * values containing a backslash are refused.
		 */
		REJECTED,
		/** An ordinary character, as in standard SQL. */
		ORDINARY
	}

	private final Dialect dialect;

	private final Backslash backslash;

	/**
	 * Rules that refuse string values containing a backslash.
	 *
	 * @param dialect dialect whose data types render column values
	 */
	public LiteralSyntax(final Dialect dialect) {
		this(dialect, Backslash.REJECTED);
	}

	/**
	 * @param dialect   dialect whose data types render column values
	 * @param backslash how the database treats a backslash in a string literal
	 */
	public LiteralSyntax(final Dialect dialect, final Backslash backslash) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
		this.backslash = Objects.requireNonNull(backslash, "backslash");
	}

	/**
	 * @return dialect whose data types render column values
	 */
	protected Dialect getDialect() {
		return dialect;
	}

	/**
	 * @return how the database treats a backslash in a string literal
	 */
	public Backslash getBackslash() {
		return backslash;
	}

	/**
	 * Renders a value as an SQL string literal.
	 * <p>
	 * The default encloses the value in {@code '} and doubles {@code '}. With
	 * {@link Backslash#REJECTED} a value containing a backslash is refused,
	 * because its meaning depends on the database or connection.
	 * </p>
	 *
	 * @param value value
	 * @return string literal, or {@code null} for {@code null}
	 * @throws IllegalArgumentException when the value contains a NUL character,
	 *                                  or a backslash that is refused
	 */
	public String toStringLiteral(final String value) {
		if (value == null) {
			return null;
		}
		if (backslash == Backslash.REJECTED && value.indexOf('\\') >= 0) {
			throw new IllegalArgumentException(
					"Backslash in a string literal is not supported for " + dialect.getProductName() + ".");
		}
		return toStandardStringLiteral(value);
	}

	/**
	 * Standard SQL string literal: {@code '} is doubled and a backslash is an
	 * ordinary character.
	 *
	 * @param value value
	 * @return string literal, or {@code null} for {@code null}
	 * @throws IllegalArgumentException when the value contains a NUL character
	 */
	protected static String toStandardStringLiteral(final String value) {
		if (value == null) {
			return null;
		}
		checkStringLiteral(value);
		return "'" + value.replace("'", "''") + "'";
	}

	/**
	 * Refuses characters that no string literal can contain.
	 *
	 * @param value value
	 * @throws IllegalArgumentException when the value contains a NUL character
	 */
	protected static void checkStringLiteral(final String value) {
		if (value.indexOf('\0') >= 0) {
			throw new IllegalArgumentException("NUL character is not supported in a string literal.");
		}
	}

	/**
	 * Renders a column value as an SQL literal with the converter, formatter and
	 * literal prefix and suffix of the column's data type. {@code null} becomes
	 * the column default of a NOT NULL column that has one, otherwise
	 * {@code NULL}.
	 *
	 * @param column column
	 * @param value  value
	 * @return SQL literal
	 */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	public String getSqlValueDefinition(final Column column, final Object value) {
		final DbDataType<?> dbDataType = dialect.getDbDataType(column);
		if (dbDataType == null) {
			column.setDataTypeName(column.getDataTypeName());
		}
		if (value == null) {
			if (column.isNotNull()) {
				if (column.getDefaultValue() != null) {
					return column.getDefaultValue();
				}
			}
			return "NULL";
		}
		ConvertObject converter = dbDataType.getConverter();
		if (converter == null) {
			converter = column.getConverter();
		}
		Formatter formatter = dbDataType.getFormatter();
		if (formatter == null) {
			formatter = column.getFormatter();
		}
		String text;
		if (column.getDataType() != null && column.getDataType().isBinary() && value instanceof String) {
			text = (String) value;
			return "'" + text + "'";
		}
		final Object obj = converter.convertObject(value);
		if (obj == null) {
			text = null;
		} else {
			text = formatter.format(obj);
		}
		final StringBuilder builder = new StringBuilder();
		if (dbDataType.getLiteralPrefix() != null) {
			builder.append(dbDataType.getLiteralPrefix());
		}
		if ("'".equals(dbDataType.getLiteralPrefix()) || "N'".equalsIgnoreCase(dbDataType.getLiteralPrefix())) {
			if ("'".equals(dbDataType.getLiteralSuffix())) {
				builder.append(text.replace("'", "''"));
			} else {
				builder.append(text);
			}
		} else {
			builder.append(text);
		}
		if (dbDataType.getLiteralSuffix() != null) {
			builder.append(dbDataType.getLiteralSuffix());
		}
		return builder.toString();
	}
}
