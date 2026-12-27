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

import static dev.sqlapp.util.CommonUtils.parseKeyValue;
import static dev.sqlapp.util.CommonUtils.trim;

import java.util.Map;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.exceptions.SqlSecurityException;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * SQLコメントの置換変数用の要素クラス
 */
public class ReplaceVariableNode extends CommentNode {
	/**
	 * 置換する文字列の長さ
	 */
	private Integer length;
	/**
	 * 置換される文字列
	 */
	private String replaceString;

	private Boolean sqlKeywordCheck = false;

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		final Object val = evalExpression(this.getExpression(), context, state);
		if (val != null) {
			sqlParameters.registerEvaluatedParameter(getExpression());
			final String text = sanitize(val.toString());
			if (this.getSqlKeywordCheck() != null && this.getSqlKeywordCheck().booleanValue()) {
				checkSqlSecurity(text);
			}
			sqlParameters.addSql(text);
			if (this.length != null) {
				sqlParameters.addSql(this.replaceString);
				sqlParameters.getSqlParts().put(this, text + this.replaceString);
			} else {
				sqlParameters.getSqlParts().put(this, text);
			}
		} else if (this.length != null) {
			sqlParameters.addSql(this.replaceString);
		}
		return true;
	}

	private void checkSqlSecurity(final String text) {
		if (containsSqlWord(text)) {
			throw new SqlSecurityException("Invalid parameter." + this.getExpression() + "=" + text);
		}
	}

	@Override
	void setExpression(final String expression) {
		ensureMutable();
		final String[] splits = expression.split(";");
		this.expression = trim(splits[0]);
		final Map<String, String> map = parseKeyValue(expression);
		for (final Map.Entry<String, String> entry : map.entrySet()) {
			if ("length".equalsIgnoreCase(entry.getKey())) {
				this.length = parseLength(entry.getValue());
			}
			if ("sqlKeywordCheck".equalsIgnoreCase(entry.getKey())) {
				this.sqlKeywordCheck = Converters.getDefault().convertObject(entry.getValue(), Boolean.class);
			}
		}
		if (this.length != null) {
			final String txt = this.getMatchText().substring(this.getMatchText().lastIndexOf("*/") + 2);
			if (this.length > txt.length()) {
				throw new IllegalArgumentException("length=" + this.length + " exceeds the dummy text length "
						+ txt.length() + ". " + this.getMatchText());
			}
			this.replaceString = txt.substring(this.length);
		}
		this.setParameterDefinition(new ParameterDefinition(this.expression));
	}

	private Integer parseLength(final String value) {
		final int result;
		try {
			result = Integer.parseInt(trim(value));
		} catch (final NumberFormatException e) {
			throw new IllegalArgumentException("Invalid length=" + value + ". " + this.getMatchText(), e);
		}
		if (result < 0) {
			throw new IllegalArgumentException("Invalid length=" + value + ". " + this.getMatchText());
		}
		return Integer.valueOf(result);
	}

	public Integer getLength() {
		return length;
	}

	public Boolean getSqlKeywordCheck() {
		return sqlKeywordCheck;
	}
}
