/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.jdbc.metadata;

import static dev.sqlapp.util.CommonUtils.emptyToNull;
import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.tripleKeyMap;
import static dev.sqlapp.util.DbUtils.close;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.UniqueConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.TripleKeyMap;

/**
 * JDBCユニーク制約読み込みクラス
 * 
 * @author satoh
 * 
 */
public class JdbcPrimaryKeyConstraintReader extends UniqueConstraintReader {

	public JdbcPrimaryKeyConstraintReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<UniqueConstraint> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		return JdbcMetadataUtils.readTables(connection, context,
				CommonUtils.coalesce(getCatalogName(context), getCatalogName()),
				CommonUtils.coalesce(getSchemaName(context), getSchemaName()), getTableName(context),
				tableContext -> readTable(connection, tableContext, productVersionInfo));
	}

	private List<UniqueConstraint> readTable(Connection connection, ParametersContext context,
			ProductVersionInfo productVersionInfo) {
		ResultSet rs = null;
		List<UniqueConstraint> list = list();
		try {
			DatabaseMetaData databaseMetaData = connection.getMetaData();
			rs = databaseMetaData.getPrimaryKeys(
					CommonUtils.coalesce(this.getCatalogName(context), this.getCatalogName()),
					CommonUtils.coalesce(this.getSchemaName(context), this.getSchemaName()),
					CommonUtils.coalesce(emptyToNull(this.getTableName(context)), emptyToNull(this.getObjectName())));
			TripleKeyMap<String, String, String, UniqueConstraint> tUkMap = tripleKeyMap();
			TripleKeyMap<String, String, String, java.util.TreeMap<Integer, String>> tColMap = tripleKeyMap();
			while (rs.next()) {
				String table_catalog = getString(rs, "TABLE_CAT");
				String table_schema = getString(rs, "TABLE_SCHEM");
				String table_name = getString(rs, TABLE_NAME);
				String columnName = getString(rs, COLUMN_NAME);
				String pk_name = getString(rs, "PK_NAME");
				int keySeq = rs.getInt("KEY_SEQ");
				UniqueConstraint uk = tUkMap.get(table_catalog, table_schema, table_name);
				java.util.TreeMap<Integer, String> colList = tColMap.get(table_catalog, table_schema, table_name);
				if (uk == null) {
					uk = new UniqueConstraint(pk_name);
					uk.setPrimaryKey(true);
					uk.setCatalogName(table_catalog);
					uk.setSchemaName(table_schema);
					uk.setTableName(table_name);
					colList = new java.util.TreeMap<>();
					tUkMap.put(table_catalog, table_schema, table_name, uk);
					tColMap.put(table_catalog, table_schema, table_name, colList);
					list.add(uk);
				}
				// KEY_SEQ orders the columns; a driver may leave gaps, such as Informix
				colList.put(keySeq, columnName);
			}
			for (UniqueConstraint uk : list) {
				java.util.TreeMap<Integer, String> colList = tColMap.get(uk.getCatalogName(), uk.getSchemaName(),
						uk.getTableName());
				uk.getColumns().add(colList.values().toArray(new String[0]));
			}
			return list;
		} catch (SQLException e) {
			throw new RuntimeException(e);
		} finally {
			close(rs);
		}
	}
}
