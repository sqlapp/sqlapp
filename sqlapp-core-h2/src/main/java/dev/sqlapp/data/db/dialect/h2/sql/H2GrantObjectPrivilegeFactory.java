/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.util.CommonUtils;

/** GRANT of a right on a table or view to a user, a role or PUBLIC. */
public class H2GrantObjectPrivilegeFactory extends SimpleSqlFactory<ObjectPrivilege, H2SqlBuilder> {
	private static final Set<String> RIGHTS = Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "ALL");

	protected boolean isGrant() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(ObjectPrivilege privilege) {
		if (CommonUtils.isEmpty(privilege.getPrivilege()) || CommonUtils.isEmpty(privilege.getObjectName())
				|| CommonUtils.isEmpty(privilege.getGranteeName()))
			throw new IllegalArgumentException("An H2 privilege requires the right, the table and the grantee");
		String right = privilege.getPrivilege().toUpperCase(Locale.ROOT);
		if (!RIGHTS.contains(right))
			throw new IllegalArgumentException("Unsupported H2 table privilege: " + right);
		if (privilege.isGrantable())
			throw new IllegalArgumentException("H2 does not support GRANT OPTION");
		if (privilege.getState() != null
				&& privilege.getState() != (isGrant() ? PrivilegeState.Grant : PrivilegeState.Revoke))
			throw new IllegalArgumentException("Privilege state conflicts with GRANT/REVOKE");
		var sql = createSqlBuilder()._add(isGrant() ? "GRANT " : "REVOKE ")._add(right)._add(" ON ");
		if (privilege.getSchemaName() != null)
			sql._add(getDialect().quote(privilege.getSchemaName()))._add(".");
		sql._add(getDialect().quote(privilege.getObjectName()))._add(isGrant() ? " TO " : " FROM ")
				._add(getDialect().quote(privilege.getGranteeName()));
		var result = new ArrayList<SqlOperation>();
		addSql(result, sql, isGrant() ? SqlType.GRANT : SqlType.REVOKE, privilege);
		return result;
	}
}
