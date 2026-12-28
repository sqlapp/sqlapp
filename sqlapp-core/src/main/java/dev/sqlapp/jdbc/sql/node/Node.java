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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import dev.sqlapp.data.DataMessageReader;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.exceptions.ExpressionExecutionException;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * Base class of immutable 2-way SQL template AST nodes.
 * <p>
 * Nodes carry only their source range, evaluation logic, and statically
 * declared parameters. Dialect, include registry, evaluator and per-evaluation
 * state are supplied at evaluation time via {@link SqlEvaluationOptions}; a
 * {@link SqlNode} provides defaults for what the caller leaves unset.
 * <p>
 * Nodes use identity equality: evaluation results such as
 * {@link SqlParameterCollection#getSqlParts()} are keyed per node instance.
 */
public abstract class Node {

	private List<Node> childNodeList = new ArrayList<>();

	/** Collected on first use; evaluation does not need it. */
	private volatile Set<ParameterDefinition> parameters;

	private String sql;

	/**
	 * The whole SQL text this node was parsed from. {@link #getIndex()} is an
	 * offset into this text.
	 */
	private String sourceSql;

	private Node parent;

	private int index;

	private boolean frozen;

	/**
	 * Whether this node always emits the same SQL shape regardless of context
	 * (used by fixed-shape batch execution instead of {@code instanceof} lists).
	 */
	public boolean isFixedSqlShape() {
		return false;
	}

	/**
	 * Returns an unmodifiable view of this node's child nodes.
	 */
	public List<Node> getChildNodes() {
		return frozen ? childNodeList : Collections.unmodifiableList(childNodeList);
	}

	/**
	 * Returns an unmodifiable set of parameters declared or referenced by this
	 * node (and its children). Parameters that cannot be determined statically
	 * are reported as {@link ParameterDefinition#unknown()}.
	 */
	public Set<ParameterDefinition> getParameters() {
		if (!frozen) {
			return Set.of();
		}
		Set<ParameterDefinition> result = parameters;
		if (result == null) {
			final Set<ParameterDefinition> collected = new LinkedHashSet<>();
			collectParameters(new HashSet<>(), collected);
			result = Collections.unmodifiableSet(collected);
			parameters = result;
		}
		return result;
	}

	/**
	 * Returns {@code true} if this node (or any descendant) has parameters that
	 * cannot be determined statically.
	 */
	public boolean hasUnknownParameters() {
		for (final ParameterDefinition def : getParameters()) {
			if (def.isUnknown()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Evaluates this node with its default options. A parsed {@link SqlNode} uses
	 * the dialect it was parsed with, and one from a {@code SqlRegistry} also uses
	 * that registry for includes.
	 */
	public SqlParameterCollection eval(final Object context) {
		return eval(context, SqlEvaluationOptions.defaults(), null);
	}

	/**
	 * Evaluates this node with the supplied evaluation options. Values they leave
	 * unset come from the defaults of this node.
	 */
	public SqlParameterCollection eval(final Object context, final SqlEvaluationOptions options) {
		return eval(context, options, null);
	}

	/**
	 * Evaluates this node with the supplied evaluation options and an optional
	 * initializer invoked on the newly created {@link SqlParameterCollection}
	 * before evaluation begins.
	 */
	public SqlParameterCollection eval(final Object context, final SqlEvaluationOptions options,
			final Consumer<SqlParameterCollection> initializer) {
		final SqlEvaluationOptions resolved = resolveOptions(options);
		final SqlParameterCollection sqlParameters = new SqlParameterCollection(resolved.getDialect());
		ContextSchemaLookup.initialize(sqlParameters, context, initializer);
		this.eval(context, sqlParameters, resolved);
		checkParameterCount(sqlParameters);
		return sqlParameters;
	}

	private static void checkParameterCount(final SqlParameterCollection sqlParameters) {
		final Dialect dialect = sqlParameters.getDialect();
		if (dialect == null || sqlParameters.getParameterSize() <= dialect.getMaxStatementParameterCount()) {
			return;
		}
		throw new IllegalArgumentException("The SQL has " + sqlParameters.getParameterSize() + " bind parameters, but "
				+ dialect.getProductName() + " accepts at most " + dialect.getMaxStatementParameterCount()
				+ " in one statement. Run it in several parts, or load the values into a table and join it");
	}

	/**
	 * Evaluates this node into an existing {@link SqlParameterCollection}, using
	 * its dialect and the default options of this node.
	 */
	public boolean eval(final Object context, final SqlParameterCollection sqlParameters) {
		return eval(context, sqlParameters, SqlEvaluationOptions.of(sqlParameters.getDialect()));
	}

	/** Options used for whatever the caller leaves unset. */
	SqlEvaluationOptions getDefaultOptions() {
		return SqlEvaluationOptions.defaults();
	}

	private SqlEvaluationOptions resolveOptions(final SqlEvaluationOptions options) {
		return options == null ? getDefaultOptions() : options.orElse(getDefaultOptions());
	}

	/**
	 * Evaluates this node into an existing {@link SqlParameterCollection} with the
	 * supplied evaluation options.
	 */
	public boolean eval(final Object context, final SqlParameterCollection sqlParameters,
			final SqlEvaluationOptions options) {
		final SqlEvaluationOptions given = options == null ? SqlEvaluationOptions.defaults() : options;
		final EvaluationState state = EvaluationState.of(
				resolveOptions(given.orElse(SqlEvaluationOptions.of(sqlParameters.getDialect()))));
		final boolean result = eval(context, sqlParameters, state);
		sqlParameters.getRowScopedParts().addAll(state.rowScopedParts());
		return result;
	}

	abstract boolean eval(Object context, SqlParameterCollection sqlParameters, EvaluationState state);

	void collectParameters(final Set<String> loopLocals, final Set<ParameterDefinition> out) {
		final List<Node> children = childNodeList;
		for (int i = 0; i < children.size(); i++) {
			children.get(i).collectParameters(loopLocals, out);
		}
	}

	void freeze() {
		if (frozen) {
			return;
		}
		freezeSubtree();
		if (childNodeList == null || childNodeList.isEmpty()) {
			childNodeList = List.of();
		} else {
			for (int i = 0; i < childNodeList.size(); i++) {
				childNodeList.get(i).freeze();
			}
			childNodeList = List.copyOf(childNodeList);
		}
		frozen = true;
	}

	/** Takes over the content of a parsed node; the children stay shared. */
	final void shareContent(final Node source) {
		ensureMutable();
		this.childNodeList = source.childNodeList;
		this.sql = source.sql;
		this.sourceSql = source.sourceSql;
		this.index = source.index;
		this.frozen = true;
	}

	/** Hook for subclasses to freeze additional child structures or collections. */
	void freezeSubtree() {
	}

	final void ensureMutable() {
		if (frozen) {
			throw new IllegalStateException("Parsed SQL node is immutable");
		}
	}

	void addChildNode(final Node node) {
		ensureMutable();
		node.setParent(this);
		childNodeList.add(node);
	}

	Object evalExpression(final String expression, final Object context, final EvaluationState state) {
		try {
			return state.evaluator().eval(expression, context);
		} catch (final RuntimeException e) {
			throw handleException(e);
		}
	}

	ExpressionExecutionException handleException(final Exception e) {
		final String message = DataMessageReader.getInstance().getMessage("ESQL00003", this.getLine(),
				this.getOffset(), this.getSql());
		throw new ExpressionExecutionException(message, e);
	}

	public int getIndex() {
		return index;
	}

	void setIndex(final int index) {
		ensureMutable();
		this.index = index;
	}

	public String getSql() {
		return sql;
	}

	void setSql(final String sql) {
		ensureMutable();
		this.sql = sql;
	}

	public Node getParent() {
		return parent;
	}

	void setParent(final Node parent) {
		ensureMutable();
		this.parent = parent;
	}

	/**
	 * The whole SQL text this node was parsed from.
	 */
	public String getSourceSql() {
		return sourceSql;
	}

	void setSourceSql(final String sourceSql) {
		ensureMutable();
		this.sourceSql = sourceSql;
	}

	/**
	 * このノードの、解析元SQL全体における行番号（1始まり）を取得します。
	 */
	public int getLine() {
		final String text = getPositionText();
		final int start = getPositionStart(text);
		int line = 1;
		for (int i = 0; i < start; i++) {
			if (text.charAt(i) == '\n') {
				line++;
			}
		}
		return line;
	}

	/**
	 * このノードの、解析元SQL全体における行内の位置（0始まり）を取得します。
	 */
	public int getOffset() {
		final String text = getPositionText();
		final int start = getPositionStart(text);
		final int lineStart = text.lastIndexOf('\n', start - 1) + 1;
		return start - lineStart;
	}

	private String getPositionText() {
		if (sourceSql != null) {
			return sourceSql;
		}
		return sql != null ? sql : "";
	}

	private int getPositionStart(final String text) {
		if (sourceSql == null) {
			return 0;
		}
		return Math.max(0, Math.min(this.getIndex(), text.length()));
	}

	@Override
	public String toString() {
		return this.getSql();
	}
}
