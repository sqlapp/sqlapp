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

package dev.sqlapp.jdbc.sql.count;

import java.util.Objects;

import dev.sqlapp.jdbc.sql.SqlLexicalSettings;

/**
 * Dialect-specific syntax used when an evaluated read query is wrapped into a
 * row count query.
 * <p>
 * A dialect that returns an instance from
 * {@link dev.sqlapp.data.db.dialect.Dialect#getCountSqlSyntax()} declares that
 * the derived-table wrapper below is valid for it. Lexical settings describe
 * how the scanner recognizes literals, quoted identifiers and comments so that
 * keywords inside them are never treated as SQL structure.
 * </p>
 */
public final class CountSqlSyntax {

	private final String countExpression;
	private final String derivedTableAlias;
	private final boolean orderByAllowedInDerivedTable;
	private final boolean unnamedColumnsAllowed;
	private final boolean duplicateColumnNamesAllowed;
	private final SqlLexicalSettings lexicalSettings;

	private CountSqlSyntax(final Builder builder) {
		this.countExpression = builder.countExpression;
		this.derivedTableAlias = builder.derivedTableAlias;
		this.orderByAllowedInDerivedTable = builder.orderByAllowedInDerivedTable;
		this.unnamedColumnsAllowed = builder.unnamedColumnsAllowed;
		this.duplicateColumnNamesAllowed = builder.duplicateColumnNamesAllowed;
		this.lexicalSettings = builder.lexicalSettings.build();
	}

	/**
	 * Creates a builder with the standard derived-table wrapper
	 * {@code SELECT COUNT(*) FROM (...) sqlapp_count}.
	 */
	public static Builder builder() {
		return new Builder();
	}

	/**
	 * Standard syntax: ANSI string literals, double-quoted identifiers, line and
	 * block comments, and ordering permitted inside a derived table.
	 */
	public static CountSqlSyntax standard() {
		return builder().build();
	}

	/** Returns a builder initialized with this syntax. */
	public Builder toBuilder() {
		final Builder builder = new Builder();
		builder.countExpression = countExpression;
		builder.derivedTableAlias = derivedTableAlias;
		builder.orderByAllowedInDerivedTable = orderByAllowedInDerivedTable;
		builder.unnamedColumnsAllowed = unnamedColumnsAllowed;
		builder.duplicateColumnNamesAllowed = duplicateColumnNamesAllowed;
		builder.lexicalSettings = lexicalSettings.toBuilder();
		return builder;
	}

	/** The outer count expression, for example {@code COUNT(*)}. */
	public String getCountExpression() {
		return countExpression;
	}

	/** Alias given to the derived table. */
	public String getDerivedTableAlias() {
		return derivedTableAlias;
	}

	/**
	 * Whether an ORDER BY without row limiting is legal inside a derived table.
	 * When false, ordering that cannot be removed safely makes conversion
	 * unsupported.
	 */
	public boolean isOrderByAllowedInDerivedTable() {
		return orderByAllowedInDerivedTable;
	}

	/** Whether an unnamed projection expression is legal inside a derived table. */
	public boolean isUnnamedColumnsAllowed() {
		return unnamedColumnsAllowed;
	}

	/** Whether duplicate projection names are legal inside a derived table. */
	public boolean isDuplicateColumnNamesAllowed() {
		return duplicateColumnNamesAllowed;
	}

	/** Whether a backslash escapes the next character inside string literals. */
	public boolean isBackslashEscapes() {
		return lexicalSettings.isBackslashEscapes();
	}

	/** Whether {@code $tag$ ... $tag$} strings are recognized. */
	public boolean isDollarQuotedStrings() {
		return lexicalSettings.isDollarQuotedStrings();
	}

	/** Whether {@code [identifier]} is a quoted identifier. */
	public boolean isBracketQuotedIdentifiers() {
		return lexicalSettings.isBracketQuotedIdentifiers();
	}

	/** Whether {@code `identifier`} is a quoted identifier. */
	public boolean isBacktickQuotedIdentifiers() {
		return lexicalSettings.isBacktickQuotedIdentifiers();
	}

	/** Whether {@code #} starts a line comment. */
	public boolean isHashLineComments() {
		return lexicalSettings.isHashLineComments();
	}

	/** Whether block comments nest. */
	public boolean isNestedBlockComments() {
		return lexicalSettings.isNestedBlockComments();
	}

	/** Whether Oracle alternative quoting {@code q'[...]'} is recognized. */
	public boolean isAlternativeQuoting() {
		return lexicalSettings.isAlternativeQuoting();
	}

	/** Returns the lexical portion of this syntax for {@link dev.sqlapp.jdbc.sql.SqlScanner}. */
	public SqlLexicalSettings toLexicalSettings() {
		return lexicalSettings;
	}

	/**
	 * Builds the count query around an already validated body.
	 */
	public String wrap(final String body) {
		return "SELECT " + countExpression + " FROM (\n" + body + "\n) " + derivedTableAlias;
	}

	@Override
	public String toString() {
		return "CountSqlSyntax[countExpression=" + countExpression + ", alias=" + derivedTableAlias
				+ ", orderByAllowedInDerivedTable=" + orderByAllowedInDerivedTable + "]";
	}

	/**
	 * Builder of {@link CountSqlSyntax}.
	 */
	public static final class Builder {
		private String countExpression = "COUNT(*)";
		private String derivedTableAlias = "sqlapp_count";
		private boolean orderByAllowedInDerivedTable = true;
		private boolean unnamedColumnsAllowed = true;
		private boolean duplicateColumnNamesAllowed = false;
		private SqlLexicalSettings.Builder lexicalSettings = SqlLexicalSettings.builder();

		private Builder() {
		}

		public Builder countExpression(final String countExpression) {
			this.countExpression = Objects.requireNonNull(countExpression, "countExpression");
			return this;
		}

		public Builder derivedTableAlias(final String derivedTableAlias) {
			this.derivedTableAlias = Objects.requireNonNull(derivedTableAlias, "derivedTableAlias");
			return this;
		}

		public Builder orderByAllowedInDerivedTable(final boolean value) {
			this.orderByAllowedInDerivedTable = value;
			return this;
		}

		public Builder unnamedColumnsAllowed(final boolean value) {
			this.unnamedColumnsAllowed = value;
			return this;
		}

		public Builder duplicateColumnNamesAllowed(final boolean value) {
			this.duplicateColumnNamesAllowed = value;
			return this;
		}

		/** Replaces all lexical flags from {@code settings}. */
		public Builder lexicalSettings(final SqlLexicalSettings settings) {
			this.lexicalSettings = Objects.requireNonNull(settings, "settings").toBuilder();
			return this;
		}

		public Builder backslashEscapes(final boolean value) {
			this.lexicalSettings.backslashEscapes(value);
			return this;
		}

		public Builder dollarQuotedStrings(final boolean value) {
			this.lexicalSettings.dollarQuotedStrings(value);
			return this;
		}

		public Builder bracketQuotedIdentifiers(final boolean value) {
			this.lexicalSettings.bracketQuotedIdentifiers(value);
			return this;
		}

		public Builder backtickQuotedIdentifiers(final boolean value) {
			this.lexicalSettings.backtickQuotedIdentifiers(value);
			return this;
		}

		public Builder hashLineComments(final boolean value) {
			this.lexicalSettings.hashLineComments(value);
			return this;
		}

		public Builder nestedBlockComments(final boolean value) {
			this.lexicalSettings.nestedBlockComments(value);
			return this;
		}

		public Builder alternativeQuoting(final boolean value) {
			this.lexicalSettings.alternativeQuoting(value);
			return this;
		}

		public CountSqlSyntax build() {
			return new CountSqlSyntax(this);
		}
	}
}
