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
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Postgresのテーブルのカラム読み込み
 * 
 * @author satoh
 * 
 */
public class PostgresColumnReader extends ColumnReader {

	protected PostgresColumnReader(Dialect dialect) {
		super(dialect);
	}

	protected String[] getType() {
		return new String[] { "r" };
	}

	@Override
	protected List<Column> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		context.put("relkind", getType());
		final List<Column> result = list();
		final List<PostgresUtils.UnissuedSequence> unissued = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Column column = createColumn(rs);
				result.add(column);
				final String relation = rs.contains("identity_unissued_relation")
						? rs.getString("identity_unissued_relation")
						: null;
				if (relation != null && column.isIdentity()) {
					unissued.add(new PostgresUtils.UnissuedSequence(relation, rs.getBigDecimal("identity_increment"),
							rs.getBigDecimal("identity_minimum"), rs.getBigDecimal("identity_maximum"),
							rs.getBoolean("identity_cycle"),
							next -> column.setIdentityLastValue(next.longValueExact())));
				}
			}
		});
		try {
			PostgresUtils.readUnissuedNextValues(connection, unissued);
		} catch (final SQLException e) {
			throw new IllegalStateException("Cannot read PostgreSQL identity next values", e);
		}
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("columns.sql");
	}

	protected Column createColumn(ExResultSet rs) throws SQLException {
		Column column = new Column();
		column.setDialect(this.getDialect());
		PostgresUtils.setColumnMetadata(rs, this.getDialect(), column);
		column.setTableName(getString(rs, "relname"));
		return column;
	}
}
