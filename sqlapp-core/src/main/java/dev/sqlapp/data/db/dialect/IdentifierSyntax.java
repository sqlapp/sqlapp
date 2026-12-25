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

import static dev.sqlapp.util.CommonUtils.isEmpty;

import java.util.regex.Pattern;

/**
 * Identifier rules of a dialect: quote characters, when a name needs quoting,
 * how quoting is escaped and removed, the case unquoted names are stored in,
 * and qualified object names.
 * <p>
 * A dialect creates its rules in {@link Dialect#createIdentifierSyntax()}. The
 * common case only chooses the quote characters and the case through a
 * constructor; a dialect with other rules subclasses this class and overrides
 * the methods that differ.
 * </p>
 */
public class IdentifierSyntax {

	private static final Pattern PLAIN_IDENTIFIER = Pattern.compile("[a-z_$][a-z0-9_$]*",
			Pattern.CASE_INSENSITIVE);

	private final char openQuote;

	private final char closeQuote;

	private final DefaultCase defaultCase;

	private final boolean storesMixedCase;

	/**
	 * Standard SQL rules: double quotes, unquoted names stored in upper case.
	 */
	public IdentifierSyntax() {
		this('"', '"');
	}

	/**
	 * Rules with other quote characters and unquoted names stored in upper case.
	 *
	 * @param openQuote  opening quote character
	 * @param closeQuote closing quote character, doubled inside a quoted name
	 */
	public IdentifierSyntax(final char openQuote, final char closeQuote) {
		this(openQuote, closeQuote, DefaultCase.UpperCase, false);
	}

	/**
	 * @param openQuote       opening quote character
	 * @param closeQuote      closing quote character, doubled inside a quoted
	 *                        name
	 * @param defaultCase     case the database gives unquoted names
	 * @param storesMixedCase whether unquoted names keep the case they were
	 *                        written in, so {@link #nativeCaseString(String)}
	 *                        leaves them unchanged
	 */
	public IdentifierSyntax(final char openQuote, final char closeQuote, final DefaultCase defaultCase,
			final boolean storesMixedCase) {
		this.openQuote = openQuote;
		this.closeQuote = closeQuote;
		this.defaultCase = defaultCase;
		this.storesMixedCase = storesMixedCase;
	}

	/**
	 * @return opening quote character
	 */
	public char getOpenQuote() {
		return openQuote;
	}

	/**
	 * @return closing quote character
	 */
	public char getCloseQuote() {
		return closeQuote;
	}

	/**
	 * @return case the database gives unquoted names
	 */
	public DefaultCase getDefaultCase() {
		return defaultCase;
	}

	/**
	 * Whether the database keeps unquoted names in the case they were written in
	 * while comparing them without regard to case.
	 */
	public boolean storesMixedCaseIdentifiers() {
		return storesMixedCase;
	}

	/**
	 * Whether the whole value is enclosed in this dialect's quote characters.
	 *
	 * @param target value
	 * @return {@code true} when the value is quoted
	 */
	public boolean isQuoted(final String target) {
		if (isEmpty(target)) {
			return false;
		}
		return target.length() >= 2 && target.charAt(0) == getOpenQuote()
				&& target.charAt(target.length() - 1) == getCloseQuote();
	}

	/**
	 * Whether a name must be quoted to keep its spelling and case. A quoted value
	 * needs no further quoting. The default quotes names that are not plain
	 * identifiers or whose case differs from {@link #getDefaultCase()}.
	 *
	 * @param target name
	 * @return {@code true} when the name must be quoted
	 */
	public boolean needQuote(final String target) {
		if (isEmpty(target)) {
			return false;
		}
		if (isQuoted(target)) {
			return false;
		}
		if (!PLAIN_IDENTIFIER.matcher(target).matches()) {
			return true;
		}
		return switch (getDefaultCase()) {
		case LowerCase -> !target.toLowerCase().equals(target);
		case UpperCase -> !target.toUpperCase().equals(target);
		default -> false;
		};
	}

	/**
	 * Quotes a name when it needs quoting and escapes the closing quote inside it.
	 * A quoted value is returned as it is.
	 *
	 * @param target name
	 * @return the name for SQL
	 */
	public String quote(final String target) {
		if (isEmpty(target)) {
			return target;
		}
		if (isQuoted(target)) {
			return target;
		}
		if (!needQuote(target)) {
			return target;
		}
		return doQuote(target);
	}

	/**
	 * Quotes the whole value as one identifier. Unlike {@link #quote(String)} the
	 * value is quoted even when it already looks quoted or needs no quoting; use
	 * this for values that are not trusted.
	 *
	 * @param target identifier
	 * @return quoted identifier, or {@code null} for {@code null}
	 */
	public String quoteIdentifier(final String target) {
		if (target == null) {
			return null;
		}
		return doQuote(target);
	}

	/**
	 * Encloses a name in quotes, escaping the quote characters inside it. The
	 * default doubles the closing quote.
	 *
	 * @param target name, not {@code null}
	 * @return quoted name
	 */
	protected String doQuote(final String target) {
		final String close = String.valueOf(getCloseQuote());
		return getOpenQuote() + target.replace(close, close + close) + close;
	}

	/**
	 * Removes one pair of outer quotes and restores escaped quotes.
	 *
	 * @param target name
	 * @return the name without quotes; an unquoted value is returned as it is
	 */
	public String unquote(final String target) {
		if (!isQuoted(target)) {
			return target;
		}
		final String close = String.valueOf(getCloseQuote());
		return target.substring(1, target.length() - 1).replace(close + close, close);
	}

	/**
	 * Converts an unquoted name to the case the database stores it in. Names
	 * are unchanged when the database {@link #storesMixedCaseIdentifiers() keeps
	 * their case}; with {@link DefaultCase#LowerCase} a quoted name is also
	 * unchanged.
	 *
	 * @param value name
	 * @return the name in the stored case
	 */
	public String nativeCaseString(final String value) {
		if (isEmpty(value) || storesMixedCaseIdentifiers()) {
			return value;
		}
		if (getDefaultCase() == DefaultCase.LowerCase) {
			return isQuoted(value) ? value : value.toLowerCase();
		}
		return value.toUpperCase();
	}

	/**
	 * @param objectName object name
	 * @return the name for SQL
	 */
	public String getObjectFullName(final String objectName) {
		return quote(objectName);
	}

	/**
	 * @param schemaName schema name, may be empty
	 * @param objectName object name
	 * @return the qualified name for SQL
	 */
	public String getObjectFullName(final String schemaName, final String objectName) {
		return getObjectFullName(null, schemaName, objectName);
	}

	/**
	 * Joins the quoted parts that are not empty with {@code '.'}.
	 *
	 * @param catalogName catalog name, may be empty
	 * @param schemaName  schema name, may be empty
	 * @param objectName  object name
	 * @return the qualified name for SQL
	 */
	public String getObjectFullName(final String catalogName, final String schemaName, final String objectName) {
		final StringBuilder builder = new StringBuilder();
		if (!isEmpty(catalogName)) {
			builder.append(quote(catalogName));
			builder.append('.');
		}
		if (!isEmpty(schemaName)) {
			builder.append(quote(schemaName));
			builder.append('.');
		}
		builder.append(quote(objectName));
		return builder.toString();
	}
}
