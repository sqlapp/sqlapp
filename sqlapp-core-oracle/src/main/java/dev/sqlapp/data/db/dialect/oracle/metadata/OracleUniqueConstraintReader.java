/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-oracle.
 *
 * sqlapp-core-oracle is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-oracle is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-oracle.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.oracle.metadata;

import static dev.sqlapp.util.CommonUtils.doubleKeyMap;
import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.UniqueConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.DoubleKeyMap;
import dev.sqlapp.util.DateUtils;

/**
 * Oracleのユニーク制約読み込みクラス
 * 
 * @author satoh
 * 
 */
public class OracleUniqueConstraintReader extends UniqueConstraintReader {

	protected OracleUniqueConstraintReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<UniqueConstraint> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<UniqueConstraint> result = list();
		final DoubleKeyMap<String, String, UniqueConstraint> map = doubleKeyMap();
		final DoubleKeyMap<String, String, List<Column>> colMap = doubleKeyMap();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String schema_name = getString(rs, "OWNER");
				String table_name = getString(rs, TABLE_NAME);
				String constraint_name = getString(rs, "CONSTRAINT_NAME");
				// String expression=getString(rs, "SEARCH_CONDITION");
				UniqueConstraint c = map.get(schema_name, constraint_name);
				List<Column> columnList = colMap.get(schema_name, constraint_name);
				if (c == null) {
					boolean primary = "P".equalsIgnoreCase(getString(rs, "CONSTRAINT_TYPE"));
					c = new UniqueConstraint(constraint_name, primary);
					columnList = list();
					c.setSchemaName(schema_name);
					c.setLastAlteredAt(DateUtils.toLocalDateTime(rs.getTimestamp("LAST_CHANGE")));
					c.setTableName(table_name);
					// CONSTRAINT_TYPE
					String deferrable = getString(rs, "DEFERRABLE");
					String deferred = getString(rs, "DEFERRED");
					c.setDeferrability(OracleMetadataUtils.getDeferrability(deferrable, deferred));
					c.setEnforced(getString(rs, "STATUS") == null ? null : "ENABLED".equalsIgnoreCase(getString(rs, "STATUS")));
					c.setValid(!"INVALID".equalsIgnoreCase(getString(rs, "INVALID")));
					c.setValidated(getString(rs, "VALIDATED") == null ? null : "VALIDATED".equals(getString(rs, "VALIDATED")));
					setSpecifics(rs, "RELY", c);
					setSpecifics(rs, "GENERATED", c);
					c.setFillFactor(dev.sqlapp.data.schemas.properties.FillFactorProperty.ofPercentFree(
							getInteger(rs, "INDEX_PCT_FREE"), OracleIndexReader.DEFAULT_PCT_FREE));
					dev.sqlapp.data.schemas.Statistics.DATA_LENGTH.setValue(rs, "DATA_LENGTH", c);
					result.add(c);
					colMap.put(schema_name, constraint_name, columnList);
					map.put(schema_name, constraint_name, c);
				}
				Column column = new Column(getString(rs, COLUMN_NAME));
				column.setTableName(table_name);
				columnList.add(column);
			}
		});
		for (UniqueConstraint c : result) {
			List<Column> columnList = colMap.get(c.getSchemaName(), c.getName());
			c.getColumns().addAll(columnList.toArray(new Column[0]));
		}
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("uniqueConstraints.sql");
	}

}
