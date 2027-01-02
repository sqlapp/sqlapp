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

import static dev.sqlapp.data.db.dialect.sybase.metadata.SybaseIndexReader.ALLOW_PAGE_LOCKS;
import static dev.sqlapp.data.db.dialect.sybase.metadata.SybaseIndexReader.ALLOW_ROW_LOCKS;
import static dev.sqlapp.data.db.dialect.sybase.metadata.SybaseIndexReader.AUTO_CREATE_STATISTICS;
import static dev.sqlapp.data.db.dialect.sybase.metadata.SybaseIndexReader.FILE_GROUP_NAME;
import static dev.sqlapp.data.db.dialect.sybase.metadata.SybaseIndexReader.PAD_INDEX;
import static dev.sqlapp.util.CommonUtils.quadKeyMap;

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
import dev.sqlapp.util.QuadKeyMap;

/**
 * SqlServerのユニーク制約読み込み
 * 
 * @author satoh
 * 
 */
public class SybaseUniqueConstraintReader extends UniqueConstraintReader {

	protected SybaseUniqueConstraintReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<UniqueConstraint> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final QuadKeyMap<String, String, String, String, UniqueConstraint> map = quadKeyMap();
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
				UniqueConstraint obj = map.get(catalog_name, schema_name, tableName, name);
				if (obj == null) {
					obj = createUniqueConstraint(rs);
					map.put(catalog_name, schema_name, tableName, name, obj);
				}
				String columnName = getString(rs, COLUMN_NAME);
				if (rs.getInt("is_descending_key") == 1) {
					obj.getColumns().add(new Column(columnName), Order.Desc);
				} else {
					obj.getColumns().add(new Column(columnName), Order.Asc);
				}
			}
		});
		return map.toList();
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("aseUniqueConstraints.sql");
	}

	protected UniqueConstraint createUniqueConstraint(ExResultSet rs) throws SQLException {
		UniqueConstraint obj = new UniqueConstraint(getString(rs, INDEX_NAME));
		obj.setCatalogName(getString(rs, CATALOG_NAME));
		obj.setSchemaName(getString(rs, SCHEMA_NAME));
		obj.setTableName(getString(rs, TABLE_NAME));
		obj.setPrimaryKey(rs.getInt("is_primary_key") == 1);
		obj.setIndexType(SybaseUtils.getIndexType(rs.getInt("type")));
		obj.setEnforced(rs.getInt("is_disabled") != 1);
		obj.setValidated(Boolean.TRUE.equals(obj.getEnforced()) ? Boolean.TRUE : null);
		obj.setFillFactor(dev.sqlapp.data.schemas.properties.FillFactorProperty.ofCatalog(getInteger(rs, FILL_FACTOR)));
		dev.sqlapp.data.schemas.Statistics.DATA_LENGTH.setValue(rs, "data_length", obj);
		setSpecifics(rs, PAD_INDEX, obj);
		setSpecifics(rs, ALLOW_ROW_LOCKS, obj);
		setSpecifics(rs, ALLOW_PAGE_LOCKS, obj);
		setSpecifics(rs, AUTO_CREATE_STATISTICS, obj);
		setSpecifics(rs, FILE_GROUP_NAME, obj);
		return obj;
	}

}
