/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoleReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Reads node-local access entities without exposing authentication secrets. */
public class ClickHouseRoleReader extends RoleReader {
	protected ClickHouseRoleReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Role> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		List<Role> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("roles.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				var object = new Role(ClickHouseAccessDefinitions.principalName(rs.getString("name")));
				object.setId(getString(rs, "id"));
				object.getSpecifics().put("clickhouse.storage", getString(rs, "storage"));
				result.add(object);
			}
		});
		ClickHouseAccessDefinitions.loadRoles(connection, getDialect(), result);
		return result;
	}
}
