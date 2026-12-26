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

import static dev.sqlapp.util.CommonUtils.eq;
import static dev.sqlapp.util.CommonUtils.eqIgnoreCase;
import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.DomainReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * PostgresのEnum読み込み
 * 
 * @author satoh
 * 
 */
public class PostgresEnumReader extends DomainReader {

	protected PostgresEnumReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Domain> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<Domain> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String schemaname = getString(rs, "nspname");
				String typname = getString(rs, "typname");
				String enumlabel = getString(rs, "enumlabel");
				Domain obj = null;
				for (Domain val : result) {
					if (eqIgnoreCase(val.getSchemaName(), schemaname) && eq(val.getName(), typname)) {
						obj = val;
						break;
					}
				}
				if (obj == null) {
					obj = new Domain(typname);
					obj.setId(getString(rs, "type_id"));
					obj.setSchemaName(schemaname);
					obj.setRemarks(getString(rs, "remarks"));
					obj.setDataTypeName(typname);
					obj.setDataType(DataType.ENUM);
					result.add(obj);
				}
				obj.getValues().add(enumlabel);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		if (productVersionInfo != null && productVersionInfo.getMajorVersion() != null
				&& (productVersionInfo.getMajorVersion() > 9
						|| (productVersionInfo.getMajorVersion() == 9 && productVersionInfo.getMinorVersion() != null
								&& productVersionInfo.getMinorVersion() >= 1))) {
			return getSqlNodeCache().getString("enums91.sql");
		}
		return getSqlNodeCache().getString("enums.sql");
	}

}
