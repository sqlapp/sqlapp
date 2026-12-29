/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.metadata.RoleMemberReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** Direct role edges, admin option and (10.1.1+) defaults in one catalog query. */
public class MariadbRoleMemberReader extends RoleMemberReader {
	private String granteeRoleName;

	public MariadbRoleMemberReader(final Dialect dialect) {
		super(dialect);
	}

	/** Explicit role filter for raw role names, including leading quote characters. */
	public void setGranteeRoleName(final String name) {
		granteeRoleName = name;
	}

	@Override
	protected String nativeCaseString(final Connection connection, final String value) {
		return value;
	}

	@Override
	protected List<RoleMember> doGetAll(final Connection connection, ParametersContext context,
			final ProductVersionInfo version) {
		context = context.clone();
		final Object grantee = context.get("grantee");
		if (granteeRoleName != null && grantee != null)
			throw new IllegalArgumentException("Set either grantee or granteeRoleName, not both");
		if (granteeRoleName != null) {
			setRoleFilter(context, granteeRoleName);
		} else if (grantee instanceof String name) {
			if (name.startsWith("'") || name.startsWith("`")) {
				context.put("granteeUser", MySqlAccount.user(name));
				context.put("granteeHost", MySqlAccount.host(name));
				context.put("granteeKind", "N");
			} else {
				setRoleFilter(context, name);
			}
		} else if (grantee != null) {
			throw new IllegalArgumentException("MariaDB grantee filter must be an account or role name string");
		}
		final String query = version.lt(10, 1, 1) ? "roleMembersLegacy.sql" : "roleMembers.sql";
		final List<RoleMember> result = new ArrayList<>();
		execute(connection, getSqlNodeCache(MariadbRoleMemberReader.class).getString(query), context,
				new ResultSetNextHandler() {
					@Override
					public void handleResultSetNext(final ExResultSet rs) throws SQLException {
						result.add(createMember(rs));
					}
				});
		return result;
	}

	private static void setRoleFilter(final ParametersContext context, final String name) {
		if (name.isBlank())
			throw new IllegalArgumentException("MariaDB role grantee filter must not be blank");
		context.put("granteeUser", name);
		context.put("granteeHost", "");
		context.put("granteeKind", "Y");
	}

	protected RoleMember createMember(final ExResultSet rs) throws SQLException {
		final var member = new RoleMember();
		final String role = getString(rs, "Role");
		final String user = getString(rs, "User");
		final String host = getString(rs, "Host");
		if (role == null || role.isBlank())
			throw new IllegalArgumentException("MariaDB membership requires a role name");
		member.setMemberRoleName(role);
		if (flag(getString(rs, "is_role"), "grantee kind")) {
			if (user == null || user.isBlank() || !"".equals(host))
				throw new IllegalArgumentException("MariaDB role grantee requires a name and empty host");
			member.setGrantee(new Role(user));
			member.getSpecifics().put("GRANTEE_KIND", "ROLE");
		} else {
			member.setGranteeName(MySqlAccount.name(user, host));
		}
		member.setAdmin(flag(getString(rs, "Admin_option"), "admin option"));
		member.setDefault(flag(getString(rs, "IS_DEFAULT"), "default role"));
		if (member.getGrantee() instanceof Role && member.isDefault())
			throw new IllegalArgumentException("MariaDB default roles apply to users, not role grantees");
		return member;
	}

	private static boolean flag(final String value, final String property) {
		if (!"Y".equals(value) && !"N".equals(value))
			throw new IllegalArgumentException("Unresolved MariaDB membership " + property + ": " + value);
		return "Y".equals(value);
	}
}
