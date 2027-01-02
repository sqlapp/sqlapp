/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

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

/** Explicit membership, including default status and ADMIN OPTION. */
public class ClickHouseRoleMemberReader extends RoleMemberReader {
	protected ClickHouseRoleMemberReader(final Dialect dialect) { super(dialect); }

	@Override
	protected List<RoleMember> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		List<RoleMember> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("roleMembers.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				var member = new RoleMember();
				member.setGranteeName(ClickHouseAccessDefinitions.principalName(rs.getString("grantee")));
				member.setMemberRoleName(ClickHouseAccessDefinitions.principalName(rs.getString("granted_role_name")));
				member.setAdmin("1".equals(getString(rs, "with_admin_option")));
				String granteeType = getString(rs, "grantee_type");
				member.setDefault("USER".equals(granteeType) && "1".equals(getString(rs, "granted_role_is_default")));
				member.getSpecifics().put("clickhouse.grantee_type", granteeType);
				result.add(member);
			}
		});
		return result;
	}
}
