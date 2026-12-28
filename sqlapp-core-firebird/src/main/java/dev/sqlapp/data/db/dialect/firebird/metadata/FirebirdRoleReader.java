/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdPrivilege;
import dev.sqlapp.data.db.metadata.RoleReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Reads Firebird Role metadata in one catalog query. */
public class FirebirdRoleReader extends RoleReader {
	protected FirebirdRoleReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Role> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Role> result = new ArrayList<>();
		execute(connection, getSqlSqlNode(version), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				result.add(createObject(rs));
			}
		});
		return result;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo version) {
		return getSqlNodeCache().getString("roles.sql");
	}

	protected Role createObject(ExResultSet rs) throws SQLException {
		Role obj = new Role(getString(rs, "role_name"));
		obj.setRemarks(getString(rs, "remarks"));
		obj.getSpecifics().put("firebird.owner", getString(rs, "owner_name"));
		return obj;
	}
}
