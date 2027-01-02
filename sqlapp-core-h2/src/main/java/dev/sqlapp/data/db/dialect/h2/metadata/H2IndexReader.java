/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-h2.
 *
 * sqlapp-core-h2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-h2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-h2.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.h2.metadata;

import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.tripleKeyMap;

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
import dev.sqlapp.util.TripleKeyMap;

/**
 * H2のインデックス読み込みクラス
 * 
 * @author satoh
 * 
 */
public class H2IndexReader extends IndexReader {

	public H2IndexReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Index> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		boolean modern = H2Versions.isModern(productVersionInfo);
		final boolean nullTreatment = H2Versions.supportsNullTreatment(productVersionInfo);
		final List<Index> result = list();
		final TripleKeyMap<String, String, String, Index> map = tripleKeyMap();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String catalog_name = getString(rs, TABLE_CATALOG);
				String schema_name = getString(rs, TABLE_SCHEMA);
				String name = getString(rs, INDEX_NAME);
				boolean uniqueness = !rs.getBoolean("non_unique");
				Index index = map.get(catalog_name, schema_name, name);
				if (index == null) {
					index = new Index(name);
					index.setCatalogName(catalog_name);
					index.setSchemaName(schema_name);
					index.setTableName(getString(rs, TABLE_NAME));
					index.setUnique(uniqueness);
					// int indexType = rs.getInt(INDEX_TYPE);
					index.setWhere(getString(rs, "filter_condition"));
					if (modern) {
						String kind = getString(rs, "INDEX_TYPE_NAME");
						if (kind != null && kind.contains("HASH"))
							index.setIndexType(dev.sqlapp.data.schemas.IndexType.Hash);
						else if (kind != null && kind.contains("SPATIAL"))
							index.setIndexType(dev.sqlapp.data.schemas.IndexType.Spatial);
						if (uniqueness && nullTreatment)
							index.setNullsDistinct(H2NullTreatment.parse(getString(rs, "NULLS_DISTINCT")));
					}
					//
					map.put(catalog_name, schema_name, name, index);
					result.add(index);
				}
				String columnName = getString(rs, COLUMN_NAME);
				index.getColumns().add(new Column(columnName), Order.parse(getString(rs, "ASC_OR_DESC")));
				if (modern)
					index.getColumns().get(columnName).setNullsOrder(
							dev.sqlapp.data.schemas.NullsOrder.parse("NULLS " + getString(rs, "NULL_ORDERING")));
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		if (H2Versions.supportsNullTreatment(productVersionInfo)) {
			return getSqlNodeCache().getString("indexes_220.sql");
		}
		if (H2Versions.isModern(productVersionInfo)) {
			return getSqlNodeCache().getString("indexes_200.sql");
		}
		return getSqlNodeCache().getString("indexes.sql");
	}

}
