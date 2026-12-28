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

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoutineArgumentReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.NamedArgument;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

public class H2FunctionArgumentReader extends RoutineArgumentReader<Function> {

	protected H2FunctionArgumentReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<NamedArgument> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final boolean modern = H2Versions.isModern(productVersionInfo);
		final List<NamedArgument> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				NamedArgument obj = createNamedArgument(rs, modern);
				result.add(obj);
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		if (H2Versions.isModern(productVersionInfo)) {
			return getSqlNodeCache().getString("functionArguments_200.sql");
		}
		return getSqlNodeCache().getString("functionArguments.sql");
	}

	protected NamedArgument createNamedArgument(ExResultSet rs) throws SQLException {
		return createNamedArgument(rs, false);
	}

	protected NamedArgument createNamedArgument(ExResultSet rs, final boolean modern) throws SQLException {
		Function routine = new Function();
		routine.setDialect(this.getDialect());
		NamedArgument obj = createObject(COLUMN_NAME);
		routine.setCatalogName(getString(rs, "ALIAS_CATALOG"));
		routine.setSchemaName(getString(rs, "ALIAS_SCHEMA"));
		routine.setName(getString(rs, "ALIAS_NAME"));
		routine.setSpecificName(modern ? getString(rs, "SPECIFIC_NAME") : getString(rs, "ALIAS_NAME"));
		obj.setCatalogName(getString(rs, "ALIAS_CATALOG"));
		obj.setSchemaName(getString(rs, "ALIAS_SCHEMA"));
		obj.setSchemaName(getString(rs, "ALIAS_SCHEMA"));
		boolean nullable = this.toBoolean(getString(rs, "NULLABLE"));
		SchemaUtils.setRoutine(obj, routine);
		Long precision = getLong(rs, "PRECISION");
		Integer scale = getInteger(rs, "SCALE");
		obj.setNotNull(!nullable);
		if (modern) {
			this.getDialect().setDbType(getString(rs, "TYPE_NAME"), precision, scale, obj);
		} else {
			DataType type = DataType.valueOf(rs.getInt("DATA_TYPE"));
			obj.setDataType(type);
			obj.setDataTypeName(type.toString());
			obj.setLength(precision);
			obj.setScale(scale);
		}
		return obj;
	}

}
