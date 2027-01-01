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

import java.sql.SQLException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.PublicDbLink;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.DateUtils;

/**
 * SQLServer2005のDBリンク作成クラス
 * 
 * @author satoh
 * 
 */
public class SqlServer2005PublicDbLinkReader extends SqlServer2000PublicDbLinkReader {

	protected SqlServer2005PublicDbLinkReader(Dialect dialect) {
		super(dialect);
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("publicDbLinks2005.sql");
	}

	@Override
	protected PublicDbLink createDbLink(ExResultSet rs) throws SQLException {
		var link = new PublicDbLink(getString(rs, "name"));
		link.setCatalogName(getString(rs, CATALOG_NAME));
		link.setId(getString(rs, "server_id"));
		link.setDataSource(getString(rs, "data_source"));
		link.setConnectionCatalog(getString(rs, "catalog"));
		link.setLastAlteredAt(DateUtils.toLocalDateTime(rs.getTimestamp("modify_date")));
		for (String key : new String[] {"product", "provider", "is_linked", "is_data_access_enabled",
				"is_rpc_out_enabled", "is_collation_compatible", "uses_remote_collation", "collation_name",
				"connect_timeout", "query_timeout", "lazy_schema_validation"})
			setSpecifics(rs, key, link);
		// Login mappings are many-to-one and cannot be represented by userId.
		// Provider strings may embed secrets; they are not schema metadata here.
		return link;
	}
}
