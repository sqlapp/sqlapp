/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-virtica.
 */
package dev.sqlapp.data.db.dialect.vertica.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoleMemberReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Reads explicit Vertica role grants. */
public class VerticaRoleMemberReader extends RoleMemberReader {
	protected VerticaRoleMemberReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RoleMember> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNodeCache().getString("roleMembers.sql");
		List<RoleMember> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				RoleMember member = new RoleMember();
				member.setGranteeName(getString(rs, GRANTEE));
				member.setMemberRoleName(getString(rs, ROLE_NAME));
				setSpecifics(rs, "GRANTOR", member);
				result.add(member);
			}
		});
		return result;
	}
}
