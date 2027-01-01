package dev.sqlapp.data.db.dialect.sqlserver.sql;

public class SqlServer2005RevokeObjectPrivilegeFactory extends SqlServer2005GrantObjectPrivilegeFactory {
	@Override protected boolean forceRevoke() { return true; }
}
