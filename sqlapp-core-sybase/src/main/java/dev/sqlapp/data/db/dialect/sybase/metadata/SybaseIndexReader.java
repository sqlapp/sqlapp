/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sybase.
 *
 * sqlapp-core-sybase is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sybase is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sybase.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.sybase.metadata;

import static dev.sqlapp.util.CommonUtils.quadKeyMap;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Order;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.QuadKeyMap;

/**
 * SqlServerのインデックス作成クラス
 * 
 * @author satoh
 * 
 */
public class SybaseIndexReader extends IndexReader {

	public SybaseIndexReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Index> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final QuadKeyMap<String, String, String, String, Index> map = quadKeyMap();
		final ParametersContext query = context.clone();
		// The function exists from ASE 15.0.
		query.put("usedPages", productVersionInfo != null && productVersionInfo.getMajorVersion() != null
				&& productVersionInfo.getMajorVersion() >= 15 ? "true" : null);
		execute(connection, node, query, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String catalog_name = getString(rs, CATALOG_NAME);
				String schema_name = getString(rs, SCHEMA_NAME);
				String name = getString(rs, INDEX_NAME);
				String tableName = getString(rs, TABLE_NAME);
				Index index = map.get(catalog_name, schema_name, tableName, name);
				if (index == null) {
					index = createIndex(rs);
					map.put(catalog_name, schema_name, tableName, name, index);
				}
				String columnName = getString(rs, COLUMN_NAME);
				if (rs.getInt("is_descending") == 1) {
					index.getColumns().add(new Column(columnName), Order.Desc);
				} else {
					index.getColumns().add(new Column(columnName), Order.Asc);
				}
			}
		});
		return map.toList();
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("aseIndexes.sql");
	}

	/**
	 * インデックス作成中の中間レベル ページの空き領域の割合
	 */
	protected static final String PAD_INDEX = "pad_index";
	/**
	 * インデックス データへのアクセスに行ロックを使用するか
	 */
	protected static final String ALLOW_ROW_LOCKS = "allow_row_locks";
	/**
	 * インデックス データへのアクセスにページ ロックを使用するか
	 */
	protected static final String ALLOW_PAGE_LOCKS = "allow_page_locks";
	protected static final String AUTO_CREATE_STATISTICS = "auto_create_statistics";
	protected static final String FILE_GROUP_NAME = "index_file_group_name";

	protected Index createIndex(ExResultSet rs) throws SQLException {
		Index index = new Index(getString(rs, INDEX_NAME));
		index.setCatalogName(getString(rs, CATALOG_NAME));
		index.setSchemaName(getString(rs, SCHEMA_NAME));
		index.setTableName(getString(rs, TABLE_NAME));
		index.setIndexType(SybaseUtils.getIndexType(rs.getInt("type")));
		boolean uniqueness = rs.getInt("is_unique") == 1;
		index.setUnique(uniqueness);
		index.setFillFactor(dev.sqlapp.data.schemas.properties.FillFactorProperty.ofCatalog(getInteger(rs, FILL_FACTOR)));
		dev.sqlapp.data.schemas.Statistics.DATA_LENGTH.setValue(rs, "data_length", index);
		setSpecifics(rs, PAD_INDEX, index);
		setSpecifics(rs, ALLOW_ROW_LOCKS, index);
		setSpecifics(rs, ALLOW_PAGE_LOCKS, index);
		setSpecifics(rs, AUTO_CREATE_STATISTICS, index);
		setSpecifics(rs, FILE_GROUP_NAME, index);
		return index;
	}
}
