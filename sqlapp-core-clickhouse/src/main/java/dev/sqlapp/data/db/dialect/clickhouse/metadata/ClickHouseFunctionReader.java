/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.FunctionReader;
import dev.sqlapp.data.db.metadata.RoutineArgumentReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** SQL UDFs are global; expose them once in the default database's Schema. */
public class ClickHouseFunctionReader extends FunctionReader {
	public ClickHouseFunctionReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Function> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Function> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("functions.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Function function = new Function(getString(rs, FUNCTION_NAME));
				function.setSchemaName("default");
				String ddl = getString(rs, "create_query");
				if (ddl == null || ddl.isBlank())
					throw new SQLException("ClickHouse SQL UDF definition unavailable: " + function.getName());
				function.setDefinition(ClickHouseViewReader.stripTerminator(ddl));
				result.add(function);
			}
		});
		return result;
	}

	@Override
	protected RoutineArgumentReader<Function> newRoutineArgumentReader() {
		return null;
	}
}
