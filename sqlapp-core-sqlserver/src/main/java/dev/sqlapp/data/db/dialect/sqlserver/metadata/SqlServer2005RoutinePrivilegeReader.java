/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Explicit SQL procedure/function permissions, fetched in one joined query. */
public class SqlServer2005RoutinePrivilegeReader extends RoutinePrivilegeReader {
	private String schemaName;
	public SqlServer2005RoutinePrivilegeReader(Dialect dialect) { super(dialect); }
	public String getSchemaName() { return schemaName; }
	public void setSchemaName(String schemaName) { this.schemaName = schemaName; }

	@Override
	protected ParametersContext defaultParametersContext(Connection connection) {
		final var context = super.defaultParametersContext(connection);
		context.put("schemaName", nativeCaseString(connection, schemaName));
		return context;
	}

	@Override
	protected List<RoutinePrivilege> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		final List<RoutinePrivilege> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("routinePrivileges2005.sql"), context, new ResultSetNextHandler() {
			@Override public void handleResultSetNext(ExResultSet rows) throws SQLException {
				final var permission = new RoutinePrivilege();
				permission.setCatalogName(getString(rows, CATALOG_NAME));
				permission.setSchemaName(getString(rows, SCHEMA_NAME));
				permission.setObjectName(getString(rows, OBJECT_NAME));
				permission.setGrantorName(getString(rows, GRANTOR));
				permission.setGranteeName(getString(rows, GRANTEE));
				permission.setPrivilege(getString(rows, "permission_name"));
				permission.setState(getString(rows, "state_desc"));
				permission.setGrantable("GRANT_WITH_GRANT_OPTION".equals(getString(rows, "state_desc")));
				setSpecifics(rows, "object_type", "OBJECT_TYPE", permission);
				result.add(permission);
			}
		});
		return result;
	}
}
