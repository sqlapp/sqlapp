/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.metadata;

import java.sql.*;
import java.util.*;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RolePrivilegeReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

public class SapHanaRolePrivilegeReader extends RolePrivilegeReader {
	protected SapHanaRolePrivilegeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RolePrivilege> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo version) {
		var result = new ArrayList<RolePrivilege>();
		execute(connection, getSqlNodeCache().getString("rolePrivileges.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				var privilege = new RolePrivilege().setGranteeName(rs.getString("GRANTEE"))
						.setGrantorName(rs.getString("GRANTOR")).setPrivilege(rs.getString("PRIVILEGE"))
						.setAdmin("TRUE".equalsIgnoreCase(rs.getString("IS_GRANTABLE")));
				setSpecifics(rs, "IS_VALID", privilege);
				result.add(privilege);
			}
		});
		return result;
	}
}
