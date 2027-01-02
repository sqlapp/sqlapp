/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.Postgres91;
import dev.sqlapp.data.db.metadata.OperatorFamilyReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.OperatorFamily;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * PostgresのOperatorFamily読み込みクラス
 * 
 * @author satoh
 * 
 */
public class Postgres83OperatorFamilyReader extends OperatorFamilyReader {

	protected Postgres83OperatorFamilyReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<OperatorFamily> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<OperatorFamily> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				OperatorFamily obj = createOperatorFamily(rs);
				result.add(obj);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		// FOR ORDER BY operators exist since 9.1
		return getSqlNodeCache()
				.getString(orderByOperators() ? "operatorFamilies91.sql" : "operatorFamilies83.sql");
	}

	private boolean orderByOperators() {
		return getDialect() instanceof Postgres91;
	}

	protected OperatorFamily createOperatorFamily(ExResultSet rs) throws SQLException {
		OperatorFamily obj = new OperatorFamily();
		obj.setDialect(this.getDialect());
		obj.setStrategyNumber(rs.getInt("operator_family_strategy"));
		obj.setOperatorClassName(getString(rs, "operator_class_name"));
		obj.setSchemaName(getString(rs, SCHEMA_NAME));
		obj.setOperatorName(getString(rs, OPERATOR_NAME));
		obj.getOperator().setSchemaName(getString(rs, "operator_schema"));
		obj.getOperator().setLeftArgument(getString(rs, "left_type"));
		obj.getOperator().setRightArgument(getString(rs, "right_type"));
		if (rs.getInt("other_types") != 0) {
			obj.getSpecifics().put(Postgres83OperatorClassReader.MEMBER_TYPES,
					getString(rs, "left_type") + ", " + getString(rs, "right_type"));
		}
		String sortFamily = orderByOperators() ? getString(rs, "sort_family") : null;
		if (sortFamily != null) {
			obj.getSpecifics().put(Postgres83OperatorClassReader.SORT_FAMILY, sortFamily);
		}
		return obj;
	}

}
