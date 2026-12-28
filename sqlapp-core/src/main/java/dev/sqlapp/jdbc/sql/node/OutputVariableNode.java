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

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * {@code /*#expr;mode*&#47;}: writes a value as SQL text.
 */
public class OutputVariableNode extends CommentNode {

	private OutputMode outputMode;

	/** @return how the value is written */
	public OutputMode getOutputMode() {
		return outputMode;
	}

	void setOutputMode(final OutputMode outputMode) {
		ensureMutable();
		this.outputMode = outputMode;
	}

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		final Object value = evalExpression(this.getExpression(), context, state);
		final Dialect dialect = sqlParameters.getDialect() != null ? sqlParameters.getDialect() : state.dialect();
		final String text = OutputValues.toSql(outputMode, value, dialect, getMatchText());
		sqlParameters.registerEvaluatedParameter(getExpression());
		if (text.isEmpty()) {
			sqlParameters.markDirectiveBoundary();
		} else {
			sqlParameters.addSql(text);
		}
		return true;
	}
}
