/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-mysql.
 *
 * sqlapp-core-mysql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-mysql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-mysql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.mysql.metadata;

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
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.Order;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.QuadKeyMap;

/**
 * MySqlのユニーク制約読み込みクラス
 * 
 * @author satoh
 * 
 */
public class MySqlUniqueConstraintReader extends UniqueConstraintReader {

	public MySqlUniqueConstraintReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<UniqueConstraint> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<UniqueConstraint> result = list();
		final QuadKeyMap<String, String, String, String, UniqueConstraint> map = CommonUtils.quadKeyMap();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String catalog_name = getString(rs, "constraint_catalog");
				String schema_name = getString(rs, "constraint_schema");
				String table_name = getString(rs, TABLE_NAME);
				String constraint_name = getString(rs, CONSTRAINT_NAME);
				UniqueConstraint c = map.get(catalog_name, schema_name, table_name, constraint_name);
				if (c == null) {
					boolean primary = !"UNIQUE".equalsIgnoreCase(getString(rs, "constraint_type"));
					c = new UniqueConstraint(constraint_name, primary);
					c.setEnforced(true).setValidated(true);
					c.setCatalogName(catalog_name);
					c.setSchemaName(schema_name);
					c.setTableName(table_name);
					c.setIndexType(IndexType.parse(getString(rs, "INDEX_TYPE")));
					c.setRemarks(getString(rs, "INDEX_COMMENT"));
					String visible = getString(rs, "IS_VISIBLE");
					if (visible != null) {
						c.setVisible("YES".equalsIgnoreCase(visible));
					}
					String ignored = getString(rs, "IGNORED");
					if (ignored != null) {
						c.setVisible(!"YES".equalsIgnoreCase(ignored));
					}
					// CONSTRAINT_TYPE
					result.add(c);
					map.put(catalog_name, schema_name, table_name, constraint_name, c);
				}
				Column column = new Column(getString(rs, COLUMN_NAME));
				column.setTableName(table_name);
				c.getColumns().add(column, Order.parse(getString(rs, "ASC_OR_DESC")))
						.setLength(getLong(rs, "SUB_PART"));
			}
		});
		readSizes(connection, context, result);
		return result;
	}

	private void readSizes(final Connection connection, final ParametersContext context,
			final List<UniqueConstraint> objects) {
		if (objects.stream().allMatch(UniqueConstraint::isPrimaryKey)) {
			return;
		}
		final java.util.Map<List<String>, Long> sizes = new java.util.HashMap<>();
		MySqlIndexSizes.read(() -> execute(connection, getSqlNodeCache().getString("indexSizes.sql"), context,
				new ResultSetNextHandler() {
					@Override
					public void handleResultSetNext(ExResultSet rs) throws SQLException {
						MySqlIndexSizes.add(sizes, rs.getString("database_name"), rs.getString("table_name"),
								rs.getString("index_name"), rs.getLong("data_length"));
					}
				}), logger::debug);
		// The primary key of InnoDB is the table itself.
		objects.stream().filter(c -> !c.isPrimaryKey()).forEach(c -> c.getStatistics()
				.setDataBytes(sizes.get(List.of(c.getSchemaName(), c.getTableName(), c.getName()))));
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("uniqueConstraints.sql");
	}
}
