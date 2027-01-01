package dev.sqlapp.data.db.dialect.sqlserver.sql;

public class SqlServer2005RevokeColumnPrivilegeFactory extends SqlServer2005GrantColumnPrivilegeFactory {
	@Override protected boolean forceRevoke() { return true; }
}
