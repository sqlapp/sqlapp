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

import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.jdbc.sql.SqlComparisonOperator;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;
import dev.sqlapp.util.CommonUtils;

/**
 * IN 句などで直前のカラム・演算子を保持するノードの基底クラス
 *
 * @author satoh
 */
public abstract class AbstractColumnNode extends CommentNode {
	/** カラム */
	private String column;
	/** 式の前の演算子 */
	private String operator;

	public String getColumn() {
		return column;
	}

	void setColumn(final String column) {
		ensureMutable();
		this.column = column;
	}

	public String getOperator() {
		return operator;
	}

	void setOperator(final String operator) {
		ensureMutable();
		this.operator = operator;
	}

	protected void addColumnOperator(final SqlParameterCollection sqlParameters, final String operator) {
		if (!CommonUtils.isEmpty(this.getColumn()) && !CommonUtils.isEmpty(this.getOperator())) {
			sqlParameters.addSql(this.getColumn());
			sqlParameters.addSql(' ');
			sqlParameters.addSql(operator);
			sqlParameters.addSql(' ');
		}
	}

	protected String getColumnOperator(final String parameterName, final Object context) {
		String op = null;
		if (!CommonUtils.isEmpty(this.getColumn()) && !CommonUtils.isEmpty(this.getOperator())) {
			if (context instanceof ParametersContext parametersContext) {
				final SqlComparisonOperator dynamicOperator = parametersContext.getOperator(parameterName);
				if (dynamicOperator != null) {
					op = dynamicOperator.getDisplayName();
				} else {
					op = this.getOperator();
				}
			} else {
				op = this.getOperator();
			}
		}
		return op;
	}
}
