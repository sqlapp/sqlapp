/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.util.CommonUtils;

/** GRANT of a role to a user, a role or PUBLIC. */
public class H2GrantRoleMemberFactory extends SimpleSqlFactory<RoleMember, H2SqlBuilder> {
	protected boolean isGrant() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(RoleMember member) {
		if (CommonUtils.isEmpty(member.getMemberRoleName()) || CommonUtils.isEmpty(member.getGranteeName()))
			throw new IllegalArgumentException("H2 role membership requires the role and its grantee");
		if (member.isAdmin() || member.isDefault())
			throw new IllegalArgumentException("H2 does not support ADMIN OPTION or default roles");
		var sql = createSqlBuilder()._add(isGrant() ? "GRANT " : "REVOKE ")
				._add(getDialect().quote(member.getMemberRoleName()))._add(isGrant() ? " TO " : " FROM ")
				._add(getDialect().quote(member.getGranteeName()));
		var result = new ArrayList<SqlOperation>();
		addSql(result, sql, isGrant() ? SqlType.GRANT : SqlType.REVOKE, member);
		return result;
	}
}
