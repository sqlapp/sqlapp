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

import java.util.Collections;
import java.util.List;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.ParameterDirection;
import dev.sqlapp.jdbc.sql.SqlComparisonOperator;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.util.AbstractIterator;
import dev.sqlapp.util.CommonUtils;

/**
 * IN 句で利用する複数のバインド変数のノード
 *
 * @author satoh
 */
public class BindVariableArrayNode extends AbstractColumnNode {

	private String parameterName;
	private DataType dataType;
	private ParameterDirection direction;

	/**
	 * Text captured in front of the column that opens an outer group, such as the
	 * parenthesis in <code>(col IN (...) OR ...)</code>. It is written once even
	 * when the condition is repeated.
	 */
	private String groupPrefix = "";

	void setBindConfig(final String parameterName, final DataType dataType, final ParameterDirection direction) {
		ensureMutable();
		this.parameterName = parameterName;
		this.dataType = dataType;
		this.direction = direction;
		this.expression = parameterName;
	}

	public String getParameterName() {
		return parameterName;
	}

	public DataType getDataType() {
		return dataType;
	}

	public ParameterDirection getDirection() {
		return direction;
	}

	@Override
	void setColumn(final String column) {
		ensureMutable();
		final int start = groupPrefixLength(column);
		this.groupPrefix = start == 0 ? "" : column.substring(0, start);
		super.setColumn(start == 0 ? column : column.substring(start));
	}

	/** Returns the end of the last parenthesis that the column text leaves open. */
	private static int groupPrefixLength(final String column) {
		if (column == null) {
			return 0;
		}
		int closed = 0;
		char quote = 0;
		for (int i = column.length() - 1; i >= 0; i--) {
			final char c = column.charAt(i);
			if (quote != 0) {
				if (c == quote) {
					quote = 0;
				}
			} else if (c == '"' || c == '`' || c == '\'') {
				quote = c;
			} else if (c == ')') {
				closed++;
			} else if (c == '(' && closed-- == 0) {
				return i + 1;
			}
		}
		return 0;
	}

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		final Object val = evalExpression(parameterName, context, state);
		final SqlParameterCollection fragment = new SqlParameterCollection(
				sqlParameters.getDialect() != null ? sqlParameters.getDialect() : state.dialect());
		fragment.addSql(groupPrefix);
		addValues(fragment, context, val);
		sqlParameters.addSql(fragment.getSql());
		fragment.getBindParameters().forEach(holder -> {
			holder.getBindParameter().setOrdinal(sqlParameters.getBindParameters().size());
			sqlParameters.add(holder);
		});
		sqlParameters.getSqlParts().put(this, fragment.getSql());
		state.recordEvaluated(this);
		return true;
	}

	static final int SPLIT_SIZE = 1000;

	private void addValues(final SqlParameterCollection sqlParameters, final Object context, final Object val) {
		final String operatorText = this.getColumnOperator(parameterName, context);
		final List<BindParameter> parameters = getParameters(context, val, operatorText);
		if (parameters.isEmpty() && context instanceof ParametersContext paramsContext) {
			paramsContext.onEmptyList(parameterName);
		}
		buildColumnOperator(operatorText, parameters, sqlParameters);
	}

	private BindParameter newBindParameter() {
		final BindParameter bp = new BindParameter();
		bp.setName(parameterName);
		if (dataType != null) {
			bp.setDataType(dataType);
		}
		if (direction != null) {
			bp.setDirection(direction);
		}
		return bp;
	}

	private List<BindParameter> getParameters(final Object context, final Object val, final String operatorText) {
		final Column column = ContextSchemaLookup.getColumn(context, parameterName);
		final List<BindParameter> parameters = CommonUtils.list();
		final SqlComparisonOperator operator = SqlComparisonOperator.parse(operatorText);
		final BindVariableArrayNode own = this;
		final AbstractIterator<Object> itr = new AbstractIterator<Object>() {
			@Override
			protected void handle(final Object obj, final int index) {
				final BindParameter parameter = newBindParameter();
				parameter.setCommentNode(own);
				final Object resolved;
				// Resolve the column from each element so that rows are read individually.
				final Column elementColumn = column != null ? column
						: obj instanceof Row row ? ContextSchemaLookup.getColumn(row, parameterName) : null;
				if (elementColumn != null) {
					parameter.setDataType(elementColumn.getDataType());
					if (obj instanceof Row row) {
						resolved = row.get(elementColumn);
					} else {
						resolved = obj;
					}
				} else if (obj instanceof Row) {
					throw new IllegalArgumentException("Column " + parameterName
							+ " was not found for a Row element. " + getMatchText());
				} else {
					resolved = obj;
				}
				if (operator != null) {
					parameter.setValue(operator.getConverter().apply(resolved));
				} else {
					parameter.setValue(resolved);
				}
				parameters.add(parameter);
			}
		};
		try {
			itr.execute(val);
		} catch (final RuntimeException e) {
			throw e;
		} catch (final Exception e) {
			throw new RuntimeException(e);
		}
		if (parameters.size() > 1) {
			// Sort a copy: a failed sort must not leave the list partially reordered.
			final List<BindParameter> sorted = CommonUtils.list(parameters);
			try {
				Collections.sort(sorted);
				return sorted;
			} catch (final ClassCastException e) {
				// Values of mutually incomparable types keep their iteration order.
			}
		}
		return parameters;
	}

	private void buildColumnOperator(final String operatorText, final List<BindParameter> parameters,
			final SqlParameterCollection sqlParameters) {
		if (this.getColumn() == null && operatorText == null) {
			if (!parameters.isEmpty()) {
				sqlParameters.addSql('(');
				sqlParameters.addAll(parameters);
				sqlParameters.addSql(')');
			}
			return;
		}
		SqlComparisonOperator operator = SqlComparisonOperator.parse(operatorText);
		if (parameters.size() > 1) {
			if (operator != null && operator.allowMultiple()) {
				buildMultipleColumnOperator(operator, parameters, sqlParameters);
			} else if (operator != null && operator.getMultipleOperator() != null) {
				operator = operator.getMultipleOperator();
				buildMultipleColumnOperator(operator, parameters, sqlParameters);
			} else if (operator != null && operator.getParameterCount() != null) {
				if (operator.getOperaterElements() != null) {
					// a <= x < b
					final String conjuction = operator.conjuction();
					sqlParameters.addSql(" ( ");
					if (parameters.size() != operator.getOperaterElements().length) {
						throw new IllegalArgumentException("name=" + this.getColumn() + ",parameter.size="
								+ parameters.size() + ", acceptableSize=" + operator.getOperaterElements().length);
					}
					for (int i = 0; i < operator.getOperaterElements().length; i++) {
						sqlParameters.addSql(conjuction, i > 0);
						final SqlComparisonOperator op = operator.getOperaterElements()[i];
						addColumnOperator(sqlParameters, op.getSqlValue());
						final BindParameter param = parameters.get(i);
						sqlParameters.add(param);
					}
					sqlParameters.addSql(" ) ");
				} else {
					// BETWEEN
					addColumnOperator(sqlParameters, operator.getSqlValue());
					final String conjuction = operator.conjuction();
					for (int i = 0; i < parameters.size(); i++) {
						sqlParameters.addSql(conjuction, i > 0);
						final BindParameter param = parameters.get(i);
						sqlParameters.add(param);
					}
				}
			} else {
				if (operator != null && operator.isNegationOperator() && operator.reverse() != null) {
					operator = operator.reverse();
					sqlParameters.addSql(" NOT ( ");
				} else {
					sqlParameters.addSql(" ( ");
				}
				for (int i = 0; i < parameters.size(); i++) {
					sqlParameters.addSql(" OR ", i > 0);
					if (operator == null) {
						addColumnOperator(sqlParameters, operatorText);
					} else {
						addColumnOperator(sqlParameters, operator.getSqlValue());
					}
					final BindParameter param = parameters.get(i);
					sqlParameters.add(param);
				}
				sqlParameters.addSql(" ) ");
			}
		} else if (parameters.size() == 1) {
			if (operator == null) {
				addColumnOperator(sqlParameters, operatorText);
				sqlParameters.add(CommonUtils.first(parameters));
			} else {
				addColumnOperator(sqlParameters, operator.getSqlValue());
				if (operator.allowMultiple()) {
					sqlParameters.addSql('(');
					sqlParameters.addAll(parameters);
					sqlParameters.addSql(')');
				} else {
					sqlParameters.add(CommonUtils.first(parameters));
				}
			}
		}
	}

	private void buildMultipleColumnOperator(final SqlComparisonOperator operator, final List<BindParameter> parameters,
			final SqlParameterCollection sqlParameters) {
		if (parameters.size() <= SPLIT_SIZE) {
			addColumnOperator(sqlParameters, operator.getSqlValue());
			sqlParameters.addSql('(');
			sqlParameters.addAll(parameters);
			sqlParameters.addSql(')');
		} else {
			final List<List<BindParameter>> splits = splitBindParameters(parameters, SPLIT_SIZE);
			sqlParameters.addSql(" ( ");
			for (int i = 0; i < splits.size(); i++) {
				if (i > 0) {
					sqlParameters.addSql(operator.isNegationOperator() ? " AND " : " OR ");
				}
				addColumnOperator(sqlParameters, operator.getSqlValue());
				sqlParameters.addSql('(');
				final List<BindParameter> params = splits.get(i);
				sqlParameters.addAll(params);
				sqlParameters.addSql(')');
			}
			sqlParameters.addSql(" ) ");
		}
	}

	private List<List<BindParameter>> splitBindParameters(final List<BindParameter> parameters, final int size) {
		final List<List<BindParameter>> result = CommonUtils.list();
		List<BindParameter> current = CommonUtils.list();
		result.add(current);
		for (int i = 0; i < parameters.size(); i++) {
			final BindParameter parameter = parameters.get(i);
			current.add(parameter);
			if (current.size() >= size && i + 1 < parameters.size()) {
				current = CommonUtils.list();
				result.add(current);
			}
		}
		return result;
	}
}
