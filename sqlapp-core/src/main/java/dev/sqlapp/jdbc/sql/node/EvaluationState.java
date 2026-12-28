/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

import java.util.HashSet;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.SqlRegistry;
import dev.sqlapp.util.eval.CachedEvaluator;
import dev.sqlapp.util.eval.mvel.CachedMvelEvaluator;

/**
 * Per-evaluation state passed down the immutable {@link Node} tree.
 */
final class EvaluationState {

	private final Dialect dialect;
	private final SqlRegistry sqlRegistry;
	private final CachedEvaluator evaluator;
	private Set<String> activeIncludes;
	private int rowScopeDepth;
	private Set<CommentNode> rowScopedParts = Set.of();

	private EvaluationState(final Dialect dialect, final SqlRegistry sqlRegistry, final CachedEvaluator evaluator) {
		this.dialect = dialect;
		this.sqlRegistry = sqlRegistry;
		this.evaluator = evaluator != null ? evaluator : CachedMvelEvaluator.getInstance();
	}

	static EvaluationState of(final SqlEvaluationOptions options) {
		return new EvaluationState(options.getDialect(), options.getSqlRegistry(), options.getEvaluator());
	}

	Dialect dialect() {
		return dialect;
	}

	SqlRegistry sqlRegistry() {
		return sqlRegistry;
	}

	CachedEvaluator evaluator() {
		return evaluator;
	}

	/** Starts evaluating nodes once per loop element or VALUES row. */
	void enterRowScope() {
		rowScopeDepth++;
	}

	void exitRowScope() {
		rowScopeDepth--;
	}

	/**
	 * Records a node whose values come from a loop element or row, also when an
	 * include separates it from the loop.
	 */
	void recordEvaluated(final CommentNode node) {
		if (rowScopeDepth > 0) {
			if (rowScopedParts.isEmpty()) {
				rowScopedParts = new HashSet<>();
			}
			rowScopedParts.add(node);
		}
	}

	Set<CommentNode> rowScopedParts() {
		return rowScopedParts;
	}

	void enterInclude(final String sqlId) {
		if (activeIncludes == null) {
			activeIncludes = new HashSet<>(4);
		}
		if (!activeIncludes.add(sqlId)) {
			throw new IllegalStateException("Circular SQL include: " + sqlId);
		}
	}

	void exitInclude(final String sqlId) {
		if (activeIncludes != null) {
			activeIncludes.remove(sqlId);
		}
	}
}
