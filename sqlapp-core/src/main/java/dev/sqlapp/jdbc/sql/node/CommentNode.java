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

import java.util.Set;

import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * SQLのコメント要素
 *
 * @author SATOH
 */
public class CommentNode extends Node {
	/**
	 * 要素にマッチした値
	 */
	private String matchText;
	/** 評価する式 */
	protected String expression;

	private ParameterDefinition parameterDefinition;

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		return true;
	}

	@Override
	void collectParameters(final Set<String> loopLocals, final Set<ParameterDefinition> out) {
		if (expression != null && !expression.isEmpty()) {
			ExpressionParameterExtractor.extract(expression, loopLocals, out);
		}
		super.collectParameters(loopLocals, out);
	}

	public String getMatchText() {
		return matchText;
	}

	void setMatchText(final String matchText) {
		ensureMutable();
		this.matchText = matchText;
	}

	public String getExpression() {
		return expression;
	}

	void setExpression(final String expression) {
		ensureMutable();
		this.expression = trim(expression);
	}

	void setParameterDefinition(final ParameterDefinition parameterDefinition) {
		ensureMutable();
		if (parameterDefinition != null && !parameterDefinition.isUnknown() && parameterDefinition.getName() == null) {
			this.parameterDefinition = null;
		} else {
			this.parameterDefinition = parameterDefinition;
		}
	}

	public ParameterDefinition getParameterDefinition() {
		return parameterDefinition;
	}

	@Override
	public String toString() {
		return this.getMatchText();
	}
}
