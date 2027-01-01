/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.sqlserver.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TableSpaceFileReader;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * SqlServer2005のファイルグループ読み込みクラス
 * 
 * @author satoh
 * 
 */
public class SqlServer2005TableSpaceReader extends SqlServer2000TableSpaceReader {

	protected SqlServer2005TableSpaceReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("tableSpaces2005.sql");
	}

	@Override
	protected TableSpace createStorageSpace(ExResultSet rs) throws SQLException {
		TableSpace obj = super.createStorageSpace(rs);
		obj.setCatalogName(getString(rs, CATALOG_NAME));
		setSpecifics(rs, "type_desc", "type", obj);
		obj.setDefault(rs.getBoolean("is_default"));
		obj.setReadOnly(rs.getBoolean("is_read_only"));
		setSpecifics(rs, "has_files", obj);
		return obj;
	}

	@Override
	protected TableSpaceFileReader newTableSpaceFileReader() {
		return new SqlServer2005TableSpaceFileReader(this.getDialect());
	}

	@Override
	protected void setMetadataDetail(Connection connection, ParametersContext context, List<TableSpace> spaces) {
		if (spaces.isEmpty())
			return;
		final var byName = new HashMap<String, TableSpace>();
		for (var space : spaces)
			byName.put(space.getName(), space);
		// One file query for the requested set, including groups with no files.
		for (var file : getTableSpaceFileReader().getAllFull(connection, context)) {
			var space = byName.get(file.getTableSpaceName());
			if (space != null)
				space.getTableSpaceFiles().add(file);
		}
	}

	@Override
	protected void setMetadataDetail(Connection connection, TableSpace space) {
		space.setDialect(getDialect()); // Files were attached by the batch hook above.
	}
}
