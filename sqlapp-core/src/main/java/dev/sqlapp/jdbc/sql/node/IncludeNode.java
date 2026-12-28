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

import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.jdbc.sql.SqlRegistry;
import dev.sqlapp.util.CommonUtils;

/**
 * SQLコメントのinclude要素
 */
public class IncludeNode extends CommentNode {

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		final SqlRegistry registry = state.sqlRegistry();
		if (registry == null) {
			throw new IllegalStateException("SQL include requires a SqlRegistry: " + getExpression());
		}
		final Dialect dialect = sqlParameters.getDialect() != null ? sqlParameters.getDialect() : state.dialect();
		final Node registered = registry.get(getExpression(), dialect);
		if (registered == null) {
			throw new IllegalArgumentException("Included SQL not found: " + getExpression());
		}
		final String sqlId = getExpression();
		state.enterInclude(sqlId);
		try {
			return registered.eval(context, sqlParameters, state);
		} finally {
			state.exitInclude(sqlId);
		}
	}

	@Override
	void collectParameters(final Set<String> loopLocals, final Set<ParameterDefinition> out) {
		// Included SQL is resolved from SqlRegistry at evaluation time; its parameters
		// cannot be determined statically.
		out.add(ParameterDefinition.unknown());
	}

	@Override
	void setExpression(final String expression) {
		ensureMutable();
		final String value = CommonUtils.trim(expression);
		if (value == null || value.length() < 2 || !((value.startsWith("'") && value.endsWith("'"))
				|| (value.startsWith("\"") && value.endsWith("\"")))) {
			throw new IllegalArgumentException("SQL include requires a quoted SQL ID");
		}
		this.expression = value.substring(1, value.length() - 1);
	}
}
