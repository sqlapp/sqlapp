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
import java.util.Set;

import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

public class ElseNode extends CommentNode {

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		if (this.getExpression() != null) {
			sqlParameters.addSql(this.getExpression());
		}
		final List<Node> children = getChildNodes();
		for (int i = 0; i < children.size(); i++) {
			children.get(i).eval(context, sqlParameters, state);
		}
		return true;
	}

	@Override
	void collectParameters(final Set<String> loopLocals, final Set<ParameterDefinition> out) {
		final List<Node> children = getChildNodes();
		for (int i = 0; i < children.size(); i++) {
			children.get(i).collectParameters(loopLocals, out);
		}
	}
}
