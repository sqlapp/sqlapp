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

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.BindParameterHolder;
import dev.sqlapp.jdbc.sql.SqlEvaluationOptions;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * Refreshes bind parameter values of an already-evaluated
 * {@link SqlParameterCollection} when the SQL structure and bind counts remain
 * unchanged.
 */
public final class SqlReEvaluator {

	private SqlReEvaluator() {
	}

	/**
	 * Refreshes bind values using the dialect recorded on {@code sqlParameters}.
	 *
	 * @return {@code true} if the existing SQL and bind structure could be reused
	 */
	public static boolean reEval(final Object context, final SqlParameterCollection sqlParameters) {
		return reEval(context, sqlParameters, SqlEvaluationOptions.of(sqlParameters.getDialect()));
	}

	/**
	 * Refreshes bind values using the given evaluation options.
	 * <p>
	 * Array bindings are refreshed only when their SQL and parameter counts remain
	 * unchanged. Non-fixed arrays inside loops or VALUES require a new evaluation
	 * and return {@code false} without updating existing values. Grouped bindings
	 * also require the recorded source row count to match.
	 *
	 * @return {@code true} if the existing SQL and bind structure could be reused
	 */
	public static boolean reEval(final Object context, final SqlParameterCollection sqlParameters,
			final SqlEvaluationOptions options) {
		final SqlEvaluationOptions given = options == null ? SqlEvaluationOptions.defaults() : options;
		final EvaluationState state = EvaluationState
				.of(given.orElse(SqlEvaluationOptions.of(sqlParameters.getDialect())));
		// Reject changed or unknown row shapes before updating scalar or grouped values.
		for (final BindParameterHolder holder : sqlParameters.getBindParameters()) {
			if (holder.getBindParameter() == null && holder.stream().anyMatch(parameter -> !parameter.isFixed())) {
				final List<Row> rows = ContextSchemaLookup.getRowList(context);
				if (rows == null || rows.isEmpty() || holder.getRowCount() != rows.size()
						|| holder.getBindParameters().size() % rows.size() != 0) {
					return false;
				}
			}
		}
		// Validate array SQL before changing any existing bind values.
		final Map<BindParameter, Object> arrayValues = new IdentityHashMap<>();
		final Map<BindVariableArrayNode, Boolean> arrays = new IdentityHashMap<>();
		for (final CommentNode part : sqlParameters.getSqlParts().keySet()) {
			if (part instanceof BindVariableArrayNode arrayNode) {
				arrays.put(arrayNode, Boolean.TRUE);
			}
		}
		for (final BindParameterHolder holder : sqlParameters.getBindParameters()) {
			for (final BindParameter parameter : holder.stream().toList()) {
				if (parameter.getCommentNode() instanceof BindVariableArrayNode arrayNode) {
					arrays.put(arrayNode, Boolean.TRUE);
				}
			}
		}
		for (final BindVariableArrayNode array : arrays.keySet()) {
			final List<BindParameter> previous = sqlParameters.getBindParameters(array);
			if (!previous.isEmpty() && previous.stream().allMatch(BindParameter::isFixed)) {
				continue;
			}
			// Loop and VALUES parameters require their original per-row context.
			if (sqlParameters.getRowScopedParts().contains(array)) {
				return false;
			}
			final SqlParameterCollection next = new SqlParameterCollection(state.dialect());
			array.eval(context, next, state);
			final List<BindParameter> updated = next.getBindParameters(array);
			if (!Objects.equals(sqlParameters.getSqlParts().get(array), next.getSql())
					|| previous.size() != updated.size()) {
				return false;
			}
			for (int i = 0; i < previous.size(); i++) {
				arrayValues.put(previous.get(i), updated.get(i).getValue());
			}
		}
		int cnt = 0;
		for (final BindParameterHolder bindParameterHolder : sqlParameters.getBindParameters()) {
			if (bindParameterHolder.getBindParameter() != null) {
				final BindParameter bindParameter = bindParameterHolder.getBindParameter();
				if (!bindParameter.isFixed()) {
					final Object value = arrayValues.containsKey(bindParameter) ? arrayValues.get(bindParameter)
							: evalScalarBind(context, bindParameter, state);
					bindParameter.setValue(value);
				}
				cnt++;
			} else {
				if (bindParameterHolder.stream().allMatch(BindParameter::isFixed)) {
					cnt += bindParameterHolder.getBindParameters().size();
					continue;
				}
				final List<Row> rows = ContextSchemaLookup.getRowList(context);
				final int rowSize = rows.size();
				final int paramSize = bindParameterHolder.getBindParameters().size();
				final int columnSize = paramSize / rowSize;
				for (int i = 0; i < rowSize; i++) {
					final Row row = rows.get(i);
					for (int j = i * columnSize; j < ((i + 1) * columnSize); j++) {
						final BindParameter bindParameter = bindParameterHolder.getBindParameters().get(j);
						if (bindParameter.isFixed()) {
							cnt++;
							continue;
						}
						if (ContextSchemaLookup.isRowNumber(bindParameter)) {
							bindParameter.setValue(SchemaUtils.getInternalRowId(row));
							cnt++;
						} else {
							final Column column = bindParameter.getColumn();
							final Object value = column != null ? row.get(column)
									: evalScalarBind(row, bindParameter, state);
							bindParameter.setValue(value);
							cnt++;
						}
					}
				}
			}
		}
		return sqlParameters.getParameterSize() == cnt;
	}

	private static Object evalScalarBind(final Object context, final BindParameter parameter,
			final EvaluationState state) {
		final CommentNode commentNode = parameter.getCommentNode();
		if (commentNode != null) {
			final Object value = ContextSchemaLookup.evalValueAndSetDataType(commentNode, context, parameter, state);
			if (commentNode instanceof BindVariableNode) {
				BindValues.requireSingle(value, parameter);
			}
			return value;
		}
		final Column column = ContextSchemaLookup.getColumn(context, parameter.getName());
		if (column != null) {
			final String parameterName = parameter.getName();
			parameter.setColumn(column);
			parameter.setName(parameterName);
			if (context instanceof Row row) {
				return row.get(column);
			}
		}
		return state.evaluator().eval(parameter.getName(), context);
	}
}
