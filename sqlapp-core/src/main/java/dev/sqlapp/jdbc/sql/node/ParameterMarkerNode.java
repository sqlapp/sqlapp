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

import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * パラメータ用の要素
 */
public class ParameterMarkerNode extends CommentNode {

	private String parameterName;
	private String parameterType;

	@Override
	public boolean isFixedSqlShape() {
		return true;
	}

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		// A declaration does not prove that the parameter was emitted in SQL.
		sqlParameters.markDirectiveBoundary();
		return true;
	}

	@Override
	void collectParameters(final Set<String> loopLocals, final Set<ParameterDefinition> out) {
		final ParameterDefinition def = getParameterDefinition();
		if (def != null && (def.isUnknown() || def.getName() != null)) {
			out.add(def);
		}
	}

	@Override
	void setExpression(final String expression) {
		ensureMutable();
		final Map<String, String> map = parseKeyValue(expression);
		for (final Map.Entry<String, String> entry : map.entrySet()) {
			if ("name".equalsIgnoreCase(entry.getKey())) {
				parameterName = entry.getValue();
			} else if ("type".equalsIgnoreCase(entry.getKey())) {
				parameterType = entry.getValue();
			}
		}
		this.setParameterDefinition(new ParameterDefinition(this.parameterName, this.parameterType));
	}
}
