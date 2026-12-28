/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-oracle.
 *
 * sqlapp-core-oracle is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-oracle is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-oracle.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.oracle.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.MaterializedViewLogColumnReader;
import dev.sqlapp.data.db.metadata.MaterializedViewLogReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.MaterializedViewLog;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Oracleのマテビューログ読込
 * 
 * @author satoh
 * 
 */
public class OracleMaterializedViewLogReader extends MaterializedViewLogReader {

	protected OracleMaterializedViewLogReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<MaterializedViewLog> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<MaterializedViewLog> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				MaterializedViewLog materializedViewLog = createMaterializedViewLog(rs, this);
				result.add(materializedViewLog);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("materializedViewLogs.sql");
	}

	protected MaterializedViewLog createMaterializedViewLog(ExResultSet rs, ResultSetNextHandler handler) throws SQLException {
		MaterializedViewLog obj = new MaterializedViewLog(getString(rs, "LOG_TABLE"));
		obj.setSchemaName(getString(rs, "LOG_OWNER"));
		obj.setMasterTableName(getString(rs, "MASTER"));
		obj.setSaveRowIds("YES".equalsIgnoreCase(getString(rs, "ROWIDS")));
		obj.setSavePrimaryKey("YES".equalsIgnoreCase(getString(rs, "PRIMARY_KEY")));
		obj.setSaveObjectId("YES".equalsIgnoreCase(getString(rs, "OBJECT_ID")));
		obj.setSaveFilterColumns("YES".equalsIgnoreCase(getString(rs, "FILTER_COLUMNS")));
		obj.setSaveSequence("YES".equalsIgnoreCase(getString(rs, "SEQUENCE")));
		obj.setIncludeNewValues("YES".equalsIgnoreCase(getString(rs, "INCLUDE_NEW_VALUES")));
		obj.setIncludeNewValues("YES".equalsIgnoreCase(getString(rs, "INCLUDE_NEW_VALUES")));
		return obj;
	}

	@Override
	protected MaterializedViewLogColumnReader newMaterializedViewLogColumnReader() {
		return new OracleMaterializedViewLogColumnReader(this.getDialect());
	}
}
