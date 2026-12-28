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

import java.util.Objects;

/**
 * Immutable SQL lexical settings used by {@link SqlScanner} to recognize
 * dialect-specific string literals, quoted identifiers and comments.
 * <p>
 * Kept separate from {@link dev.sqlapp.jdbc.sql.count.CountSqlSyntax} so that
 * dialects without an automatic count wrapper can still declare their lexical
 * rules.
 * </p>
 * <p>
 * Known limitation: Informix {@code { ... }} brace comments are intentionally
 * not modeled because they cannot be distinguished lexically from JDBC escape
 * syntax such as {@code {call ...}}.
 * </p>
 */
public final class SqlLexicalSettings {

	private static final SqlLexicalSettings STANDARD = builder().build();

	private final boolean backslashEscapes;
	private final boolean doubleQuoteBackslashEscapes;
	private final boolean backtickBackslashEscapes;
	private final boolean dollarQuotedStrings;
	private final boolean alternativeQuoting;
	private final boolean bracketQuotedIdentifiers;
	private final boolean backtickQuotedIdentifiers;
	private final boolean hashLineComments;
	private final boolean dashLineCommentRequiresWhitespace;
	private final boolean nestedBlockComments;

	private SqlLexicalSettings(final Builder builder) {
		this.backslashEscapes = builder.backslashEscapes;
		this.doubleQuoteBackslashEscapes = builder.doubleQuoteBackslashEscapes;
		this.backtickBackslashEscapes = builder.backtickBackslashEscapes;
		this.dollarQuotedStrings = builder.dollarQuotedStrings;
		this.alternativeQuoting = builder.alternativeQuoting;
		this.bracketQuotedIdentifiers = builder.bracketQuotedIdentifiers;
		this.backtickQuotedIdentifiers = builder.backtickQuotedIdentifiers;
		this.hashLineComments = builder.hashLineComments;
		this.dashLineCommentRequiresWhitespace = builder.dashLineCommentRequiresWhitespace;
		this.nestedBlockComments = builder.nestedBlockComments;
	}

	/**
	 * Standard SQL lexical settings: single-quoted strings with doubled quotes,
	 * double-quoted identifiers, {@code --} line comments and non-nested
	 * {@code /* ... *\/} block comments.
	 */
	public static SqlLexicalSettings standard() {
		return STANDARD;
	}

	/** Creates a builder initialized with standard SQL settings. */
	public static Builder builder() {
		return new Builder();
	}

	/** Returns a builder initialized with this settings instance. */
	public Builder toBuilder() {
		final Builder builder = new Builder();
		builder.backslashEscapes = backslashEscapes;
		builder.doubleQuoteBackslashEscapes = doubleQuoteBackslashEscapes;
		builder.backtickBackslashEscapes = backtickBackslashEscapes;
		builder.dollarQuotedStrings = dollarQuotedStrings;
		builder.alternativeQuoting = alternativeQuoting;
		builder.bracketQuotedIdentifiers = bracketQuotedIdentifiers;
		builder.backtickQuotedIdentifiers = backtickQuotedIdentifiers;
		builder.hashLineComments = hashLineComments;
		builder.dashLineCommentRequiresWhitespace = dashLineCommentRequiresWhitespace;
		builder.nestedBlockComments = nestedBlockComments;
		return builder;
	}

	/** Whether a backslash escapes the next character inside single-quoted string literals. */
	public boolean isBackslashEscapes() {
		return backslashEscapes;
	}

	/** Whether a backslash escapes the next character inside double-quoted text. */
	public boolean isDoubleQuoteBackslashEscapes() {
		return doubleQuoteBackslashEscapes;
	}

	/** Whether a backslash escapes the next character inside backtick-quoted identifiers. */
	public boolean isBacktickBackslashEscapes() {
		return backtickBackslashEscapes;
	}

	/** Whether {@code $tag$ ... $tag$} strings and {@code E'...'} escape strings are recognized. */
	public boolean isDollarQuotedStrings() {
		return dollarQuotedStrings;
	}

	/** Whether Oracle alternative quoting {@code q'[...]'} / {@code nq'[...]'} is recognized. */
	public boolean isAlternativeQuoting() {
		return alternativeQuoting;
	}

	/** Whether {@code [identifier]} is a quoted identifier. */
	public boolean isBracketQuotedIdentifiers() {
		return bracketQuotedIdentifiers;
	}

	/** Whether {@code `identifier`} is a quoted identifier. */
	public boolean isBacktickQuotedIdentifiers() {
		return backtickQuotedIdentifiers;
	}

	/** Whether {@code #} starts a line comment. */
	public boolean isHashLineComments() {
		return hashLineComments;
	}

	/** Whether {@code --} starts a line comment only when followed by whitespace or end of input. */
	public boolean isDashLineCommentRequiresWhitespace() {
		return dashLineCommentRequiresWhitespace;
	}

	/** Whether {@code /* ... *\/} block comments nest. */
	public boolean isNestedBlockComments() {
		return nestedBlockComments;
	}

	@Override
	public boolean equals(final Object obj) {
		if (this == obj) {
			return true;
		}
		if (!(obj instanceof SqlLexicalSettings other)) {
			return false;
		}
		return backslashEscapes == other.backslashEscapes
				&& doubleQuoteBackslashEscapes == other.doubleQuoteBackslashEscapes
				&& backtickBackslashEscapes == other.backtickBackslashEscapes
				&& dollarQuotedStrings == other.dollarQuotedStrings
				&& alternativeQuoting == other.alternativeQuoting
				&& bracketQuotedIdentifiers == other.bracketQuotedIdentifiers
				&& backtickQuotedIdentifiers == other.backtickQuotedIdentifiers
				&& hashLineComments == other.hashLineComments
				&& dashLineCommentRequiresWhitespace == other.dashLineCommentRequiresWhitespace
				&& nestedBlockComments == other.nestedBlockComments;
	}

	@Override
	public int hashCode() {
		return Objects.hash(backslashEscapes, doubleQuoteBackslashEscapes, backtickBackslashEscapes,
				dollarQuotedStrings, alternativeQuoting, bracketQuotedIdentifiers, backtickQuotedIdentifiers,
				hashLineComments, dashLineCommentRequiresWhitespace, nestedBlockComments);
	}

	@Override
	public String toString() {
		return "SqlLexicalSettings[backslashEscapes=" + backslashEscapes
				+ ", doubleQuoteBackslashEscapes=" + doubleQuoteBackslashEscapes
				+ ", backtickBackslashEscapes=" + backtickBackslashEscapes
				+ ", dollarQuotedStrings=" + dollarQuotedStrings
				+ ", alternativeQuoting=" + alternativeQuoting
				+ ", bracketQuotedIdentifiers=" + bracketQuotedIdentifiers
				+ ", backtickQuotedIdentifiers=" + backtickQuotedIdentifiers
				+ ", hashLineComments=" + hashLineComments
				+ ", dashLineCommentRequiresWhitespace=" + dashLineCommentRequiresWhitespace
				+ ", nestedBlockComments=" + nestedBlockComments + "]";
	}

	/** Builder of {@link SqlLexicalSettings}. */
	public static final class Builder {
		private boolean backslashEscapes = false;
		private boolean doubleQuoteBackslashEscapes = false;
		private boolean backtickBackslashEscapes = false;
		private boolean dollarQuotedStrings = false;
		private boolean alternativeQuoting = false;
		private boolean bracketQuotedIdentifiers = false;
		private boolean backtickQuotedIdentifiers = false;
		private boolean hashLineComments = false;
		private boolean dashLineCommentRequiresWhitespace = false;
		private boolean nestedBlockComments = false;

		private Builder() {
		}

		public Builder backslashEscapes(final boolean value) {
			this.backslashEscapes = value;
			return this;
		}

		public Builder doubleQuoteBackslashEscapes(final boolean value) {
			this.doubleQuoteBackslashEscapes = value;
			return this;
		}

		public Builder backtickBackslashEscapes(final boolean value) {
			this.backtickBackslashEscapes = value;
			return this;
		}

		public Builder dollarQuotedStrings(final boolean value) {
			this.dollarQuotedStrings = value;
			return this;
		}

		public Builder alternativeQuoting(final boolean value) {
			this.alternativeQuoting = value;
			return this;
		}

		public Builder bracketQuotedIdentifiers(final boolean value) {
			this.bracketQuotedIdentifiers = value;
			return this;
		}

		public Builder backtickQuotedIdentifiers(final boolean value) {
			this.backtickQuotedIdentifiers = value;
			return this;
		}

		public Builder hashLineComments(final boolean value) {
			this.hashLineComments = value;
			return this;
		}

		public Builder dashLineCommentRequiresWhitespace(final boolean value) {
			this.dashLineCommentRequiresWhitespace = value;
			return this;
		}

		public Builder nestedBlockComments(final boolean value) {
			this.nestedBlockComments = value;
			return this;
		}

		public SqlLexicalSettings build() {
			return new SqlLexicalSettings(this);
		}
	}
}
