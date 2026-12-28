/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-firebird.
 *
 * sqlapp-core-firebird is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-firebird is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-firebird.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.firebird.metadata;

import static dev.sqlapp.util.CommonUtils.tripleKeyMap;
import static dev.sqlapp.util.CommonUtils.trim;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.UniqueConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Order;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.TripleKeyMap;

/**
 * Firebirdのユニーク制約読み込みクラス
 * 
 * @author satoh
 * 
 */
public class FirebirdUniqueConstraintReader extends UniqueConstraintReader {

	public FirebirdUniqueConstraintReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<UniqueConstraint> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final TripleKeyMap<String, String, String, UniqueConstraint> map = tripleKeyMap();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String catalog_name = null;
				String schema_name = null;
				String table_name = trim(getString(rs, TABLE_NAME));
				String constraint_name = trim(getString(rs, CONSTRAINT_NAME));
				// String expression=getString(rs, "SEARCH_CONDITION");
				boolean primary = !"unique".equalsIgnoreCase(trim(getString(rs, "CONSTRAINT_TYPE")));
				UniqueConstraint c = map.get(catalog_name, schema_name, constraint_name);
				if (c == null) {
					c = new UniqueConstraint(constraint_name, primary);
					c.setEnforced(true).setValidated(true);
					c.setPrimaryKey(primary);
					c.setCatalogName(catalog_name);
					c.setSchemaName(schema_name);
					c.setTableName(table_name);
					c.setEnforced(!rs.getBoolean("INDEX_INACTIVE"));
					c.setValidated(Boolean.TRUE.equals(c.getEnforced()) ? Boolean.TRUE : null);
					String indexName = trim(getString(rs, INDEX_NAME));
					if (indexName != null && !indexName.startsWith("RDB$"))
						c.getSpecifics().put("firebird.indexName", indexName);
					else if (indexName != null)
						c.getSpecifics().put("firebird.catalog.indexName", indexName);
					map.put(catalog_name, schema_name, constraint_name, c);
				}
				Column column = new Column(trim(getString(rs, COLUMN_NAME)));
				Order order = null;
				boolean isDesc = rs.getBoolean("IS_DESC");
				if (isDesc) {
					order = Order.Desc;
				} else {
					order = Order.Asc;
				}
				column.setTableName(table_name);
				c.getColumns().add(column, order);
			}
		});
		return map.toList();
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("uniqueConstraints.sql");
	}

}
