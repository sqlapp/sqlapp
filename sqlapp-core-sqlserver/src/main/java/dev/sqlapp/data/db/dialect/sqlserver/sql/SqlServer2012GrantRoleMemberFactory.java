/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.RoleMember;

/** One direct database-role membership; other edges are untouched. */
public class SqlServer2012GrantRoleMemberFactory extends SimpleSqlFactory<RoleMember, SqlServerSqlBuilder> {
	protected boolean isGrant() { return true; }

	@Override
	public List<SqlOperation> createSql(final RoleMember member) {
		final String role = SqlServerPrincipalNames.quote(member.getMemberRoleName(), "role name");
		final String grantee = SqlServerPrincipalNames.quote(member.getGranteeName(), "member principal name");
		if (member.isAdmin() || member.isDefault() || !member.getSpecifics().isEmpty()) {
			throw new IllegalArgumentException("SQL Server memberships do not support ADMIN OPTION, default-role settings or membership specifics");
		}
		if ("public".equalsIgnoreCase(member.getMemberRoleName())) {
			throw new IllegalArgumentException("SQL Server public membership is implicit and cannot be added or removed");
		}
		final String type = member.getMemberRole().getSpecifics().get("type");
		if (type != null && !"DATABASE_ROLE".equals(type) && !"R".equals(type)) {
			throw new IllegalArgumentException("SQL Server membership targets must be database roles, not application or server roles");
		}
		final var builder = createSqlBuilder()._add("ALTER ROLE ")._add(role)
				._add(isGrant() ? " ADD MEMBER " : " DROP MEMBER ")._add(grantee);
		final List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, isGrant() ? SqlType.GRANT : SqlType.REVOKE, member);
		return result;
	}
}
