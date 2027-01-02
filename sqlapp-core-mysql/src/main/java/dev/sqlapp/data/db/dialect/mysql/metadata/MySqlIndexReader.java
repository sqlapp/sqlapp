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
import static dev.sqlapp.util.CommonUtils.quadKeyMap;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.Order;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.QuadKeyMap;

/**
 * MySqlのインデックス読み込みクラス
 * 
 * @author satoh
 * 
 */
public class MySqlIndexReader extends IndexReader {

	public MySqlIndexReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Index> doGetAll(final Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<Index> result = list();
		final QuadKeyMap<String, String, String, String, Index> map = quadKeyMap();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String catalog_name = getString(rs, TABLE_CATALOG);
				String schema_name = getString(rs, TABLE_SCHEMA);
				String name = getString(rs, INDEX_NAME);
				String tableName = getString(rs, TABLE_NAME);
				String columnName = getString(rs, COLUMN_NAME);
				String expression = getString(rs, "EXPRESSION");
				String indexType = getString(rs, "INDEX_TYPE");
				Index index = map.get(catalog_name, schema_name, tableName, name);
				Long subPart = getLong(rs, "SUB_PART");
				if (index == null) {
					index = new Index(name);
					index.setCatalogName(catalog_name);
					index.setSchemaName(schema_name);
					index.setTableName(tableName);
					index.setRemarks(getString(rs, "INDEX_COMMENT"));
					index.setIndexType(IndexType.parse(indexType));
					index.setUnique(rs.getInt("NON_UNIQUE") == 0);
					result.add(index);
					map.put(catalog_name, schema_name, tableName, name, index);
				}
				String visible = getString(rs, "IS_VISIBLE");
				if (visible != null) {
					index.setVisible("YES".equalsIgnoreCase(visible));
				}
				String ignored = getString(rs, "IGNORED");
				if (ignored != null) {
					index.setVisible(!"YES".equalsIgnoreCase(ignored));
				}
				// index.setCompression("DISABLED".equalsIgnoreCase(getString(rs,
				// "COMPRESSION")));
				// setDbSpecificInfo(rs, "LOGGING", index);
				dev.sqlapp.data.schemas.ReferenceColumn referenceColumn;
				// A functional key part: MySQL reports no COLUMN_NAME, OceanBase its
				// hidden SYS_NC column.
				if (expression != null) {
					referenceColumn = index.getColumns().add(expression);
					referenceColumn.setOrder(Order.parse(getString(rs, "ASC_OR_DESC")));
				} else {
					referenceColumn = index.getColumns().add(new Column(columnName),
							Order.parse(getString(rs, "ASC_OR_DESC")));
				}
				referenceColumn.setLength(subPart);
			}
		});
		readSizes(connection, context, result);
		return result;
	}

	private void readSizes(final Connection connection, final ParametersContext context,
			final List<Index> objects) {
		if (objects.isEmpty()) {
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
		objects.stream().filter(index -> !"PRIMARY".equals(index.getName())).forEach(index -> index.getStatistics()
				.setDataBytes(sizes.get(List.of(index.getSchemaName(), index.getTableName(), index.getName()))));
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("indexes.sql");
	}

}
