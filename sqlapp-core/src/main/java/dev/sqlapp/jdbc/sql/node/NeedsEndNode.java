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

import dev.sqlapp.jdbc.sql.SqlParameterCollection;

public abstract class NeedsEndNode extends CommentNode {

	/**
	 * 子供の全要素のevalを実施する
	 */
	protected boolean evalChildren(final Object context, final SqlParameterCollection sqlParameters,
			final EvaluationState state) {
		final List<Node> children = this.getChildNodes();
		final int size = children.size();
		boolean result = false;
		for (int i = 0; i < size; i++) {
			final Node element = children.get(i);
			if (element instanceof SqlPartNode part) {
				sqlParameters.addSql(part.getSql());
				result = true;
			} else if (element instanceof CommentNode commentElement) {
				if (commentElement.eval(context, sqlParameters, state)) {
					result = true;
				}
			}
		}
		return result;
	}
}
