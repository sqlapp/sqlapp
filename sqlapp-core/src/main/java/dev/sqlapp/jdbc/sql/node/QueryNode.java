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

import java.util.Set;

import dev.sqlapp.data.parameter.ParameterDefinition;
import dev.sqlapp.jdbc.sql.FetchDirection;
import dev.sqlapp.jdbc.sql.GeneratedKey;
import dev.sqlapp.jdbc.sql.ResultSetConcurrency;
import dev.sqlapp.jdbc.sql.ResultSetHoldability;
import dev.sqlapp.jdbc.sql.ResultSetType;
import dev.sqlapp.jdbc.sql.SqlParameterCollection;

/**
 * JDBCのクエリのノード
 *
 * @author tatsuo satoh
 */
public class QueryNode extends CommentNode {

	private Integer fetchSize = 1024;
	private ResultSetType resultSetType = ResultSetType.getDefault();
	private ResultSetConcurrency resultSetConcurrency = ResultSetConcurrency.getDefault();
	private ResultSetHoldability resultSetHoldability = ResultSetHoldability.getDefault();
	private GeneratedKey generatedKey = GeneratedKey.getDefault();
	private FetchDirection fetchDirection = FetchDirection.getDefault();

	@Override
	boolean eval(final Object context, final SqlParameterCollection sqlParameters, final EvaluationState state) {
		sqlParameters.setResultSetConcurrency(this.getResultSetConcurrency());
		sqlParameters.setResultSetHoldability(this.getResultSetHoldability());
		sqlParameters.setResultSetType(this.getResultSetType());
		sqlParameters.setFetchSize(this.getFetchSize());
		sqlParameters.setFetchDirection(this.getFetchDirection());
		sqlParameters.setGeneratedKey(this.getGeneratedKey());
		sqlParameters.markDirectiveBoundary();
		return true;
	}

	@Override
	void collectParameters(final Set<String> loopLocals, final Set<ParameterDefinition> out) {
		// Execution settings only; no template parameters.
	}

	public Integer getFetchSize() {
		return fetchSize;
	}

	void setFetchSize(final Integer fetchSize) {
		ensureMutable();
		this.fetchSize = fetchSize;
	}

	public ResultSetType getResultSetType() {
		return resultSetType;
	}

	void setResultSetType(final ResultSetType resultSetType) {
		ensureMutable();
		this.resultSetType = resultSetType;
	}

	public ResultSetConcurrency getResultSetConcurrency() {
		return resultSetConcurrency;
	}

	void setResultSetConcurrency(final ResultSetConcurrency resultSetConcurrency) {
		ensureMutable();
		this.resultSetConcurrency = resultSetConcurrency;
	}

	public ResultSetHoldability getResultSetHoldability() {
		return resultSetHoldability;
	}

	void setResultSetHoldability(final ResultSetHoldability resultSetHoldability) {
		ensureMutable();
		this.resultSetHoldability = resultSetHoldability;
	}

	public FetchDirection getFetchDirection() {
		return fetchDirection;
	}

	void setFetchDirection(final FetchDirection fetchDirection) {
		ensureMutable();
		this.fetchDirection = fetchDirection;
	}

	public GeneratedKey getGeneratedKey() {
		return generatedKey;
	}

	void setGeneratedKey(final GeneratedKey generatedKey) {
		ensureMutable();
		this.generatedKey = generatedKey;
	}
}
