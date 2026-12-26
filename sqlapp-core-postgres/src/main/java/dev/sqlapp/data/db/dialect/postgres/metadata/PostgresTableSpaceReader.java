/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.Postgres92;
import dev.sqlapp.data.db.metadata.TableSpaceFileReader;
import dev.sqlapp.data.db.metadata.TableSpaceReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.CommonUtils;

/**
 * Postgresのテーブルスペース読み込みクラス
 * 
 * @author satoh
 * 
 */
public class PostgresTableSpaceReader extends TableSpaceReader {

	protected PostgresTableSpaceReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<TableSpace> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<TableSpace> result = CommonUtils.list();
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
		String name = getString(rs, "spcname");
		TableSpace obj = new TableSpace(name);
		obj.setOwnerName(getString(rs, "usename"));
		String location = getLocation(rs);
		if (!CommonUtils.isEmpty(location)) {
			obj.setLocation(location);
		}
		obj.setRemarks(getString(rs, "remarks"));
		return obj;
	}

	/**
	 * pg_tablespace.spclocation exists up to PostgreSQL 9.1; later versions have a
	 * function, see {@link Postgres92TableSpaceReader}.
	 */
	protected String getLocation(ExResultSet rs) throws SQLException {
		return getDialect() instanceof Postgres92 ? null : getString(rs, "spclocation");
	}

	@Override
	protected TableSpaceFileReader newTableSpaceFileReader() {
		return null;
	}
}
