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

import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.split;
import static dev.sqlapp.util.CommonUtils.unwrap;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.NamedArgument;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.SeparatedStringBuilder;

public class PostgresRoutinePrivilegeReader extends RoutinePrivilegeReader {

	protected PostgresRoutinePrivilegeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RoutinePrivilege> doGetAll(final Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<RoutinePrivilege> result = list();
		final PostgresTypeLookup types = new PostgresTypeLookup(connection, getDialect());
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				RoutinePrivilege obj = createPrivilege(rs, types);
				result.add(obj);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("routinePrivileges.sql");
	}

	protected RoutinePrivilege createPrivilege(ExResultSet rs, PostgresTypeLookup types) throws SQLException {
		RoutinePrivilege obj = new RoutinePrivilege();
		obj.setCatalogName(getString(rs, CATALOG_NAME));
		obj.setSchemaName(getString(rs, "ROUTINE_SCHEMA"));
		obj.setObjectName(getString(rs, ROUTINE_NAME));
		obj.setPrivilege(getString(rs, PRIVILEGE_TYPE));
		obj.setGrantorName(getString(rs, GRANTOR));
		obj.setGranteeName(getString(rs, GRANTEE));
		obj.setGrantable("YES".equals(getString(rs, "IS_GRANTABLE")));
		obj.setHierarchy("YES".equals(getString(rs, "WITH_HIERARCHY")));
		int argNo = rs.getInt("pronargs");
		SeparatedStringBuilder builder = new SeparatedStringBuilder(",");
		obj.getSpecifics().put("ROUTINE_KIND", rs.getString("routine_kind"));
		if (argNo > 0) {
			String allArgTypes = unwrap(rs.getString("proargtypes"), "{", "}");
			if (allArgTypes != null) {
				String[] argArray = split(allArgTypes, "[, ]");
				List<NamedArgument> arguments = types.get(argArray);
				for (NamedArgument argument : arguments) {
					builder.add(PostgresUtils.typeName(argument));
				}
			}
		}
		obj.setSpecificName(obj.getObjectName() + "(" + builder.toString() + ")");
		return obj;
	}
}
