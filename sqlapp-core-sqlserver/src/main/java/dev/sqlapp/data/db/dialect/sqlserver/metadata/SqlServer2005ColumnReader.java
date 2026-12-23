/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.sqlserver.metadata;

import static dev.sqlapp.util.CommonUtils.isEmpty;
import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.trim;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * SQLServer2005のカラム読み込み
 * 
 * @author satoh
 * 
 */
public class SqlServer2005ColumnReader extends SqlServer2000ColumnReader {

	protected SqlServer2005ColumnReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Column> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<Column> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Column column = createColumn(rs);
				result.add(column);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("columns2005.sql");
	}

	@Override
	protected Column createColumn(ExResultSet rs) throws SQLException {
		Column column = super.createColumn(rs);
		column.setFormula(getString(rs, "formula"));
		column.setFormulaPersisted(rs.getBoolean("formula_persisted"));
		String check_definition = SqlServerUtils.replaceNames(
				trim(SqlServerUtils.unwrapParentheses(getString(rs, "check_definition"))), column.getName());
		String check_constraint_name = getString(rs, "check_constraint_name");
		if (!isEmpty(check_definition)) {
			CheckConstraint checkConstraint = new CheckConstraint(check_constraint_name, check_definition);
			column.setCheckConstraint(checkConstraint);
		}
		// if (column.getDataType() == Types.UUID) {
		// setDbSpecificInfo(rs, "is_rowguidcol", column);
		// }
		Boolean identityInsert = this.getBoolean(rs, "is_not_for_replication");
		if (identityInsert != null && identityInsert.booleanValue()) {
			setSpecifics(rs, "is_not_for_replication", column);
		}
		setSpecifics(rs, "xmlschema", column);
		if (rs.contains("default_name"))
			setSpecifics(rs, "default_name", column);
		return column;
	}
}
