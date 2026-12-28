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
import dev.sqlapp.jdbc.sql.ParameterDirection;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoutineArgumentReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.NamedArgument;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.SchemaUtils;

/**
 * DB2 Function Argument Reader
 * 
 * @author satoh
 * 
 */
public class Db2FunctionArgumentReader extends RoutineArgumentReader<Function> {

	protected Db2FunctionArgumentReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<NamedArgument> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNode(productVersionInfo);
		final List<NamedArgument> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				NamedArgument column = createArgument(rs);
				if (column != null) {
					result.add(column);
				}
			}
		});
		return result;
	}

	protected NamedArgument createArgument(ExResultSet rs) throws SQLException {
		String argumentName = getString(rs, "PARMNAME");
		if (argumentName == null) {
			return null;
		}
		Function routine = new Function(getString(rs, "ROUTINE_NAME"));
		routine.setSchemaName(getString(rs, "SCHEMA_NAME"));
		routine.setSpecificNameLiteral(getString(rs, "SPECIFIC_NAME"));
		NamedArgument obj = createObject(argumentName);
		obj.setSchemaName(routine.getSchemaName());
		SchemaUtils.setRoutine(obj, routine);
		Long length = this.getLong(rs, "LENGTH");
		Integer scale = this.getInteger(rs, "SCALE");
		obj.setCollation(getString(rs, "COLLATIONNAME"));
		obj.setDefaultValue(getString(rs, "DEFAULT"));
		obj.setRemarks(getString(rs, REMARKS));
		String rowType = getString(rs, "ROWTYPE");
		if ("B".equalsIgnoreCase(rowType)) {
			obj.setDirection(ParameterDirection.Inout);
		} else if ("O".equalsIgnoreCase(rowType)) {
			obj.setDirection(ParameterDirection.Output);
		} else if ("P".equalsIgnoreCase(rowType)) {
			obj.setDirection(ParameterDirection.Input);
		}
		String productDataType = getString(rs, "TYPENAME");
		this.getDialect().setDbType(productDataType, length, scale, obj);
		retainNativeType(rs, obj);
		return obj;
	}

	private void retainNativeType(ExResultSet rs, NamedArgument argument) throws SQLException {
		if (!(getDialect() instanceof dev.sqlapp.data.db.dialect.db2.Db2_1110))
			return;
		for (String key : List.of("TYPENAME", "TYPESCHEMA", "TYPEMODULENAME", "LENGTH", "SCALE", "CODEPAGE",
				"TYPESTRINGUNITS", "STRINGUNITSLENGTH", "LOCATOR")) {
			String value = getString(rs, key);
			if (value != null && !value.isBlank())
				argument.getSpecifics().put(key, value);
		}
	}

	protected SqlNode getSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache()
				.getString(getDialect() instanceof dev.sqlapp.data.db.dialect.db2.Db2_1110 ? "functionArguments1110.sql"
						: "functionArguments.sql");
	}

}
