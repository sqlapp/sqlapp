/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.RoleMember;

/** Explicit grants; default-role selection is a separate user-level operation. */
public class ClickHouseGrantRoleMemberFactory extends SimpleSqlFactory<RoleMember, ClickHouseSqlBuilder> {
	protected boolean grant() { return true; }

	@Override
	public List<SqlOperation> createSql(RoleMember member) {
		if (member.getMemberRoleName() == null || member.getMemberRoleName().isBlank()
				|| member.getGranteeName() == null || member.getGranteeName().isBlank())
			throw new IllegalArgumentException("ClickHouse role membership requires a role and grantee");
		if (grant() && member.isDefault())
			throw new UnsupportedOperationException("ClickHouse default roles require a complete user-level DEFAULT ROLE list; "
					+ "generate the GRANT with default=false and set DEFAULT ROLE explicitly");
		var sql = createSqlBuilder()._add(grant() ? "GRANT " : "REVOKE ").name(member.getMemberRoleName())
				._add(grant() ? " TO " : " FROM ").name(member.getGranteeName());
		if (grant() && member.isAdmin())
			sql._add(" WITH ADMIN OPTION");
		var operation = createOperation(sql.toString(), grant() ? SqlType.GRANT : SqlType.REVOKE, member);
		return List.of(operation);
	}
}
