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

import static dev.sqlapp.util.CommonUtils.trim;

import java.util.regex.Pattern;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.exceptions.SqlSecurityException;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * 出力変数用の要素
 */
public class OutputVariableNode extends CommentNode {

	/**
	 * 出力方法
	 */
	public enum OutputMode {
		/** 数値・真偽値、または安全な文字だけの値を出力 */
		DEFAULT,
		/** 文字列リテラルとして出力 */
		LITERAL,
		/** クォートした識別子として出力 */
		IDENTIFIER,
		/** 加工せずに出力 */
		RAW;
	}

	private static final Pattern SAFE_TEXT = Pattern.compile("[\\p{L}\\p{N}_.]*");

	private OutputMode outputMode = OutputMode.DEFAULT;

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		final Object val = evalExpression(this.getExpression(), context, state);
		if (val != null) {
			sqlParameters.registerEvaluatedParameter(getExpression());
			final Dialect dialect = sqlParameters.getDialect() != null ? sqlParameters.getDialect() : state.dialect();
			final String out = toSql(val, dialect);
			if (out == null || out.isEmpty()) {
				sqlParameters.markDirectiveBoundary();
			} else {
				sqlParameters.addSql(out);
			}
		} else {
			sqlParameters.markDirectiveBoundary();
		}
		return true;
	}

	@Override
	void setExpression(final String expression) {
		ensureMutable();
		String text = trim(expression);
		OutputMode mode = OutputMode.DEFAULT;
		if (text != null) {
			final String[] parts = text.split("\\s*;\\s*");
			text = parts[0];
			for (int i = 1; i < parts.length; i++) {
				final OutputMode option = parseOption(parts[i], expression);
				if (mode != OutputMode.DEFAULT && mode != option) {
					throw new IllegalArgumentException("Conflicting output options: " + expression);
				}
				mode = option;
			}
		}
		super.setExpression(text);
		this.outputMode = mode;
	}

	private static OutputMode parseOption(final String option, final String expression) {
		if ("literal".equalsIgnoreCase(option)) {
			return OutputMode.LITERAL;
		} else if ("identifier".equalsIgnoreCase(option)) {
			return OutputMode.IDENTIFIER;
		} else if ("raw".equalsIgnoreCase(option)) {
			return OutputMode.RAW;
		}
		throw new IllegalArgumentException("Unknown output option [" + option + "]: " + expression);
	}

	public OutputMode getOutputMode() {
		return outputMode;
	}

	protected String toSql(final Object val, final Dialect dialect) {
		final String converted = Converters.getDefault().convertString(val, val.getClass());
		final String text = converted != null ? converted : val.toString();
		switch (outputMode) {
		case RAW:
			return text;
		case LITERAL:
			return toLiteral(text, dialect);
		case IDENTIFIER:
			return toIdentifier(text, dialect);
		default:
			if (val instanceof Number || val instanceof Boolean) {
				return text;
			}
			if (!SAFE_TEXT.matcher(text).matches()) {
				throw new SqlSecurityException("Unsafe value for " + this.getMatchText()
						+ ". Use a bind variable, ;literal or ;raw. value=" + text);
			}
			return text;
		}
	}

	private String toLiteral(final String text, final Dialect dialect) {
		if (dialect == null) {
			if (text.indexOf('\\') >= 0 || text.indexOf('\0') >= 0) {
				throw new SqlSecurityException("Backslash or NUL is not supported in " + this.getMatchText()
						+ " without a dialect. Use a bind variable.");
			}
			return "'" + text.replace("'", "''") + "'";
		}
		try {
			return dialect.toStringLiteral(text);
		} catch (final IllegalArgumentException e) {
			throw new SqlSecurityException(e.getMessage() + " " + this.getMatchText() + ". Use a bind variable.");
		}
	}

	private String toIdentifier(final String text, final Dialect dialect) {
		if (text.isEmpty()) {
			return text;
		}
		if (text.indexOf('\0') >= 0) {
			throw new SqlSecurityException("NUL character is not supported in " + this.getMatchText() + ".");
		}
		if (dialect == null) {
			return "\"" + text.replace("\"", "\"\"") + "\"";
		}
		return dialect.quoteIdentifier(text);
	}
}
