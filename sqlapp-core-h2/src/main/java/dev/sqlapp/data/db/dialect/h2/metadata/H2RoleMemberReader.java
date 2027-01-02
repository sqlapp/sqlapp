/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoleMemberReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Roles granted to users, roles and PUBLIC. H2 shows them to administrators
 * only, and has neither an ADMIN OPTION nor default roles.
 */
public class H2RoleMemberReader extends RoleMemberReader {
	protected H2RoleMemberReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RoleMember> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		var result = new ArrayList<RoleMember>();
		execute(connection, getSqlNodeCache().getString("roleMembers.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				result.add(new RoleMember().setMemberRoleName(getString(rs, "GRANTEDROLE"))
						.setGranteeName(getString(rs, "GRANTEE")));
			}
		});
		return result;
	}
}
