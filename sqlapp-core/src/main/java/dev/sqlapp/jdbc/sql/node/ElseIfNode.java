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

import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * SQLコメントのelse If要素
 */
public class ElseIfNode extends NeedsEndNode {

	@Override
	void setExpression(final String expression) {
		super.setExpression(expression);
		setParameterDefinition(new ParameterDefinition(expression));
	}

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		final boolean eval = evalBoolean(context, state);
		if (eval) {
			evalChildren(context, sqlParameters, state);
			return true;
		}
		return false;
	}

	protected boolean evalBoolean(final Object context, final EvaluationState state) {
		try {
			return state.evaluator().evalBoolean(this.getExpression(), context);
		} catch (final RuntimeException e) {
			throw handleException(e);
		}
	}
}
