/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Reads the routine permissions of {@code sysprotects} in an order that can be replayed. */
public class SybaseRoutinePrivilegeReader extends RoutinePrivilegeReader {

	protected SybaseRoutinePrivilegeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RoutinePrivilege> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo version) {
		final List<RoutinePrivilege> result = list();
		final var node = getSqlNodeCache().getString("routinePrivileges.sql");
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final var privilege = new RoutinePrivilege();
				privilege.setCatalogName(getString(rs, CATALOG_NAME));
				privilege.setSchemaName(getString(rs, SCHEMA_NAME));
				privilege.setObjectName(getString(rs, OBJECT_NAME));
				privilege.setPrivilege(SybasePrivileges.name(rs));
				privilege.setState(SybasePrivileges.state(rs));
				privilege.setGrantable(SybasePrivileges.grantable(rs));
				privilege.setGranteeName(getString(rs, GRANTEE));
				privilege.setGrantorName(getString(rs, GRANTOR));
				result.add(privilege);
			}
		});
		return result;
	}
}
