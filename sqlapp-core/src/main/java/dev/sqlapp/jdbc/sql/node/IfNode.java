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

import static dev.sqlapp.util.CommonUtils.list;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * SQLコメントのIf要素
 */
public class IfNode extends NeedsEndNode {

	private List<ElseIfNode> elseIfNodes = list();

	private ElseNode elseNode;

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		sqlParameters.markDirectiveBoundary();
		boolean result = false;
		final boolean eval = evalBoolean(context, state);
		if (eval) {
			result = evalChildren(context, sqlParameters, state);
		} else {
			final int size = elseIfNodes.size();
			for (int i = 0; i < size; i++) {
				final ElseIfNode elseIfNode = elseIfNodes.get(i);
				if (elseIfNode.eval(context, sqlParameters, state)) {
					result = true;
					break;
				}
			}
			if (!result && elseNode != null) {
				result = elseNode.eval(context, sqlParameters, state);
			}
		}
		sqlParameters.markDirectiveBoundary();
		return result;
	}

	@Override
	void collectParameters(final Set<String> loopLocals, final Set<ParameterDefinition> out) {
		super.collectParameters(loopLocals, out);
		for (int i = 0; i < elseIfNodes.size(); i++) {
			elseIfNodes.get(i).collectParameters(loopLocals, out);
		}
		if (elseNode != null) {
			elseNode.collectParameters(loopLocals, out);
		}
	}

	@Override
	void freezeSubtree() {
		if (elseIfNodes == null || elseIfNodes.isEmpty()) {
			elseIfNodes = List.of();
		} else {
			for (int i = 0; i < elseIfNodes.size(); i++) {
				elseIfNodes.get(i).freeze();
			}
			elseIfNodes = List.copyOf(elseIfNodes);
		}
		if (elseNode != null) {
			elseNode.freeze();
		}
	}

	public List<ElseIfNode> getElseIfNodes() {
		return Collections.unmodifiableList(elseIfNodes);
	}

	void addElseIfNode(final ElseIfNode branch) {
		ensureMutable();
		branch.setParent(this);
		elseIfNodes.add(branch);
	}

	protected boolean evalBoolean(final Object context, final EvaluationState state) {
		try {
			return state.evaluator().evalBoolean(this.getExpression(), context);
		} catch (final RuntimeException e) {
			throw handleException(e);
		}
	}

	public ElseNode getElseNode() {
		return elseNode;
	}

	void setElseNode(final ElseNode elseNode) {
		ensureMutable();
		this.elseNode = elseNode;
		if (elseNode != null) {
			elseNode.setParent(this);
		}
	}

	@Override
	void setExpression(final String expression) {
		super.setExpression(expression);
		this.setParameterDefinition(new ParameterDefinition(expression));
	}
}
