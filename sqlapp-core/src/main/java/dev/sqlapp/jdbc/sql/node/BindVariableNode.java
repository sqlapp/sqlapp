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

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.jdbc.sql.BindParameter;
import dev.sqlapp.jdbc.sql.ParameterDirection;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * バインド変数用の要素
 */
public class BindVariableNode extends CommentNode {

	private String parameterName;
	private DataType dataType;
	/** Column of a type declared with brackets, such as VARCHAR[], or null. */
	private Column arrayColumn;
	private ParameterDirection direction;

	@Override
	public boolean isFixedSqlShape() {
		return true;
	}

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		final BindParameter parameter = newBindParameter();
		parameter.setCommentNode(this);
		parameter.setValue(evalValue(context, parameter, state));
		sqlParameters.add(parameter);
		return true;
	}

	/** Evaluates the value and sets the type of the parameter. */
	Object evalValue(final Object context, final BindParameter parameter, final EvaluationState state) {
		final Object value = ContextSchemaLookup.evalValueAndSetDataType(this, context, parameter, state);
		BindValues.setArray(parameter, arrayColumn, value);
		BindValues.requireSingle(value, parameter);
		return value;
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
}
