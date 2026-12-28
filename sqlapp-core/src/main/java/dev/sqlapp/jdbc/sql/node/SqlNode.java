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

import java.util.List;

import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.jdbc.sql.GeneratedKey;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * Root node of a parsed, immutable 2-way SQL template.
 */
public class SqlNode extends Node {

	private final SqlType sqlType;

	private final SqlEvaluationOptions defaultOptions;

	SqlNode(final SqlType sqlType, final SqlEvaluationOptions defaultOptions) {
		this.sqlType = sqlType;
		this.defaultOptions = defaultOptions;
	}

	/**
	 * Creates a frozen fixed-text SQL node without parsing template directives.
	 */
	public SqlNode(final String sql) {
		this(null, SqlEvaluationOptions.defaults());
		final SqlPartNode sqlPart = new SqlPartNode();
		sqlPart.setSql(sql);
		sqlPart.setSourceSql(sql);
		this.setSourceSql(sql);
		this.addChildNode(sqlPart);
		this.freeze();
	}

	/**
	 * Creates a frozen fixed-text SQL node without parsing template directives.
	 */
	public static SqlNode ofLiteral(final String sql) {
		return new SqlNode(sql);
	}

	/**
	 * Returns a template with the same content that uses {@code options} for
	 * whatever the caller of {@code eval} leaves unset, for example the registry
	 * for {@code /*include 'id'*&#47;}. This node is not changed.
	 */
	public SqlNode withDefaultOptions(final SqlEvaluationOptions options) {
		final SqlNode result = new SqlNode(sqlType, options == null ? SqlEvaluationOptions.defaults() : options);
		result.shareContent(this);
		return result;
	}

	/** The options used for whatever the caller of {@code eval} leaves unset. */
	@Override
	public SqlEvaluationOptions getDefaultOptions() {
		return defaultOptions;
	}

	public SqlType getSqlType() {
		return this.sqlType;
	}

	/**
	 * @return whether {@code /*%statement generatedKeys=true*&#47;} asks for the
	 *         generated keys of this statement
	 */
	public boolean returnsGeneratedKeys() {
		return getChildNodes().stream().anyMatch(node -> node instanceof StatementNode statement
				&& statement.getGeneratedKey() == GeneratedKey.RETURN_GENERATED_KEYS);
	}

	@Override
	public boolean isFixedSqlShape() {
		return true;
	}

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		final List<Node> nodes = getChildNodes();
		final int size = nodes.size();
		for (int i = 0; i < size; i++) {
			nodes.get(i).eval(context, sqlParameters, state);
		}
		return true;
	}

	/**
	 * offsetパラメータを取得します。
	 *
	 * @return offsetパラメータ
	 */
	public ParameterDefinition getOffsetParameter() {
		return getParameterByName(ParameterDefinition.OFFSET_KEY_PARANETER_NAME);
	}

	/**
	 * rowパラメータを取得します。
	 *
	 * @return rowパラメータ
	 */
	public ParameterDefinition getRowParameter() {
		return getParameterByName(ParameterDefinition.ROW_KEY_PARANETER_NAME);
	}

	/**
	 * countSqlパラメータを取得します。
	 *
	 * @return countSqlパラメータ
	 */
	public ParameterDefinition getCountSqlParameter() {
		return getParameterByName(ParameterDefinition.COUNTSQL_KEY_PARANETER_NAME);
	}

	/**
	 * 指定した名前のパラメータを取得します。
	 *
	 * @param name パラメータ名
	 * @return パラメータ
	 */
	public ParameterDefinition getParameterByName(final String name) {
		if (name == null) {
			return null;
		}
		for (final ParameterDefinition def : getParameters()) {
			if (!def.isUnknown() && name.equals(def.getName())) {
				return def;
			}
		}
		return null;
	}

	@Override
	public String toString() {
		final StringBuilder builder = new StringBuilder();
		final List<Node> nodes = getChildNodes();
		final int size = nodes.size();
		for (int i = 0; i < size; i++) {
			builder.append(nodes.get(i).toString());
		}
		return builder.toString();
	}
}
