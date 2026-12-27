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
import java.util.List;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.ParameterDirection;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * IN 句で利用する複数のバインド変数のノード
 *
 * @author satoh
 */
public class BindVariableArrayNode extends CommentNode {

	private String parameterName;
	private DataType dataType;
	/** Column of a type declared with brackets, such as VARCHAR[], or null. */
	private Column arrayColumn;
	private ParameterDirection direction;

	/**
	 * The column and <code>IN</code> or <code>NOT IN</code> as written, or null for
	 * any other text before the list, which stays in the static SQL.
	 */
	private String predicate;
	private boolean negated;

	void setPredicate(final String predicate, final boolean negated) {
		ensureMutable();
		this.predicate = predicate;
		this.negated = negated;
	}

	void setBindConfig(final String parameterName, final DataType dataType, final int arrayDimension,
			final ParameterDirection direction) {
		ensureMutable();
		this.parameterName = parameterName;
		this.dataType = dataType;
		this.arrayColumn = BindValues.arrayColumn(parameterName, dataType, arrayDimension);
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
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		final List<BindParameter> parameters = getParameters(context, evalExpression(parameterName, context, state));
		if (parameters.isEmpty()) {
			throw new IllegalArgumentException("List parameter " + parameterName
					+ " is empty or null. Put the condition inside /*if isNotEmpty(" + parameterName
					+ ")*/ ... /*end*/, or do not run the statement for an empty list");
		}
		final Dialect dialect = sqlParameters.getDialect() != null ? sqlParameters.getDialect() : state.dialect();
		final SqlParameterCollection fragment = new SqlParameterCollection(dialect);
		addList(fragment, parameters, dialect);
		sqlParameters.addSql(fragment.getSql());
		fragment.getBindParameters().forEach(holder -> {
			holder.getBindParameter().setOrdinal(sqlParameters.getBindParameters().size());
			sqlParameters.add(holder);
		});
		sqlParameters.getSqlParts().put(this, fragment.getSql());
		state.recordEvaluated(this);
		return true;
	}

	private void addList(final SqlParameterCollection sqlParameters, final List<BindParameter> parameters,
			final Dialect dialect) {
		final int size = parameters.size();
		final int max = dialect == null ? Integer.MAX_VALUE : dialect.getMaxInListSize();
		if (size <= max) {
			addPredicate(sqlParameters, parameters);
			return;
		}
		if (predicate == null) {
			throw new IllegalArgumentException("List parameter " + parameterName + " has " + size + " elements, but "
					+ dialect.getProductName() + " accepts at most " + max
					+ " in one list. Only a condition such as column IN /*" + parameterName
					+ "*/(0) can be divided; write a plain column before IN, or supply fewer elements");
		}
		sqlParameters.addSql(" ( ");
		for (int from = 0; from < size; from += max) {
			if (from > 0) {
				sqlParameters.addSql(negated ? " AND " : " OR ");
			}
			addPredicate(sqlParameters, parameters.subList(from, Math.min(size, from + max)));
		}
		sqlParameters.addSql(" ) ");
	}

	private void addPredicate(final SqlParameterCollection sqlParameters, final List<BindParameter> parameters) {
		sqlParameters.addSql(predicate);
		sqlParameters.addSql('(');
		sqlParameters.addAll(parameters);
		sqlParameters.addSql(')');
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

	private List<BindParameter> getParameters(final Object context, final Object val) {
		final Column column = ContextSchemaLookup.getColumn(context, parameterName);
		final List<Object> elements = BindValues.toElements(val);
		final List<BindParameter> parameters = new ArrayList<>(elements.size());
		for (final Object element : elements) {
			final BindParameter parameter = newBindParameter();
			parameter.setCommentNode(this);
			// Resolve the column from each element so that rows are read individually.
			final Column elementColumn = column != null ? column
					: element instanceof Row row ? ContextSchemaLookup.getColumn(row, parameterName) : null;
			if (elementColumn != null) {
				parameter.setDataType(elementColumn.getDataType());
				if (elementColumn.getArrayDimension() > 0) {
					parameter.setColumn(elementColumn);
					parameter.setName(parameterName);
				}
				parameter.setValue(element instanceof Row row ? row.get(elementColumn) : element);
			} else if (element instanceof Row) {
				throw new IllegalArgumentException(
						"Column " + parameterName + " was not found for a Row element. " + getMatchText());
			} else {
				parameter.setValue(element);
			}
			BindValues.setArray(parameter, arrayColumn, parameter.getValue());
			parameters.add(parameter);
		}
		return parameters;
	}
}
