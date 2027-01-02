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

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TableLinkReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.TableLink;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * H2のテーブルリンク読み込みクラス
 * 
 * @author satoh
 * 
 */
public class H2TableLinkReader extends TableLinkReader {

	protected H2TableLinkReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<TableLink> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<TableLink> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String table_Catalog = getString(rs, TABLE_CATALOG);
				String table_Schema = getString(rs, TABLE_SCHEMA);
				String table_Name = getString(rs, TABLE_NAME);
				String definition = getString(rs, "SQL");
				// long lastMod=rs.getLong("LAST_MODIFICATION");
				TableLink tableLink = new TableLink(table_Name);
				tableLink.setRemarks(getString(rs, REMARKS));
				tableLink.setCatalogName(table_Catalog);
				tableLink.setSchemaName(table_Schema);
				// tableLink.setCreated(toTimestamp(lastMod));
				H2TableLinkDefinitions.apply(tableLink, definition);
				result.add(tableLink);
			}
		});
		if (!result.isEmpty() && H2Versions.isModern(productVersionInfo)) {
			H2TableLinkDefinitions.readFromScript(connection, result);
		}
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		if (H2Versions.isModern(productVersionInfo)) {
			return getSqlNodeCache().getString("tableLinks_200.sql");
		}
		return getSqlNodeCache().getString("tableLinks.sql");
	}
}
