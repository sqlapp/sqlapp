/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.jdbc.metadata;

import static dev.sqlapp.util.CommonUtils.emptyToNull;
import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.DbUtils.close;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.FunctionReader;
import dev.sqlapp.data.db.metadata.RoutineArgumentReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.util.CommonUtils;

/**
 * 汎用の関数読み込みクラス
 * 
 * @author satoh
 * 
 */
public class JdbcFunctionReader extends FunctionReader {

	public JdbcFunctionReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Function> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		ExResultSet rs = null;
		try {
			DatabaseMetaData databaseMetaData = connection.getMetaData();
			rs = new ExResultSet(databaseMetaData.getFunctions(
					CommonUtils.coalesce(emptyToNull(this.getCatalogName(context)), emptyToNull(this.getCatalogName())),
					CommonUtils.coalesce(emptyToNull(this.getSchemaName(context)), emptyToNull(this.getSchemaName())),
					CommonUtils.coalesce(emptyToNull(this.getObjectName(context)), emptyToNull(this.getObjectName()))));
			List<Function> result = list();
			while (rs.next()) {
				Function obj = createFunction(rs);
				result.add(obj);
			}
			return result;
		} catch (SQLException e) {
			throw new RuntimeException(e);
		} finally {
			close(rs);
		}
	}

	@Override
	protected void setMetadataDetail(Connection connection, ParametersContext context, List<Function> functions)
			throws SQLException {
		if (functions.isEmpty()) {
			return;
		}
		RoutineArgumentReader<?> reader = setReaderParameter(getRoutineArgumentReader(), functions);
		var arguments = getObjectKeyMap(connection, reader);
		for (Function function : functions) {
			function.setDialect(getDialect());
			String name = function.getSpecificName() == null ? function.getName() : function.getSpecificName();
			var values = arguments.get(function.getCatalogName(), function.getSchemaName(), name);
			if (values != null) {
				function.getArguments().addAll(values);
			}
			if (reader instanceof JdbcFunctionArgumentReader jdbcReader) {
				jdbcReader.applyReturning(function);
			}
		}
	}

	protected Function createFunction(ExResultSet rs) throws SQLException {
		String catalog_name = getString(rs, "FUNCTION_CAT");
		String schema_name = getString(rs, "FUNCTION_SCHEM");
		String function_name = getString(rs, "FUNCTION_NAME");
		String specific_name = getString(rs, "SPECIFIC_NAME");
		Function obj = new Function(function_name);
		obj.setCatalogName(catalog_name);
		obj.setSchemaName(schema_name);
		obj.setSpecificName(specific_name);
		obj.setRemarks(getString(rs, "REMARKS"));
		return obj;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.metadata.RoutineReader#newRoutineArgumentReader()
	 */
	@Override
	protected RoutineArgumentReader<?> newRoutineArgumentReader() {
		return new JdbcFunctionArgumentReader(this.getDialect());
	}
}
