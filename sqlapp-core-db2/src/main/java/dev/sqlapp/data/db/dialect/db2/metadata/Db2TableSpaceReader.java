/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-db2.
 *
 * sqlapp-core-db2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-db2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-db2.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.db2.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TableSpaceFileReader;
import dev.sqlapp.data.db.metadata.TableSpaceReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.util.DateUtils;

/**
 * DB2 table space Reader
 * 
 * @author satoh
 * 
 */
public class Db2TableSpaceReader extends TableSpaceReader {

	protected Db2TableSpaceReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<TableSpace> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<TableSpace> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				TableSpace tableSpace = createTableSpace(rs);
				result.add(tableSpace);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("tableSpaces.sql");
	}

	protected TableSpace createTableSpace(ExResultSet rs) throws SQLException {
		String name = getString(rs, TABLESPACE_NAME);
		TableSpace tableSpace = new TableSpace(name);
		String ownerType = this.getString(rs, "OWNERTYPE");
		if ("U".equalsIgnoreCase(ownerType)) {
			String owner = this.getString(rs, "OWNER");
			tableSpace.setOwnerName(owner);
		}
		tableSpace.setRemarks(this.getString(rs, "REMARKS"));
		tableSpace.setCreatedAt(DateUtils.toLocalDateTime(this.getTimestamp(rs, "CREATE_TIME")));
		setSpecifics(rs, "EXTENTSIZE", tableSpace);
		setSpecifics(rs, "PREFETCHSIZE", tableSpace);
		setSpecifics(rs, "OVERHEAD", tableSpace);
		setSpecifics(rs, "TRANSFERRATE", tableSpace);
		setSpecifics(rs, "WRITEOVERHEAD", tableSpace);
		setSpecifics(rs, "WRITETRANSFERRATE", tableSpace);
		setSpecifics(rs, "PAGESIZE", tableSpace);
		return tableSpace;
	}

	@Override
	protected TableSpaceFileReader newTableSpaceFileReader() {
		return null;
	}
}
