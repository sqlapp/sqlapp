/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

public class SqlServer2012RevokeRoleMemberFactory extends SqlServer2012GrantRoleMemberFactory {
	@Override protected boolean isGrant() { return false; }
}
