package dev.sqlapp.data.db.dialect.sqlserver.sql;

public class SqlServer2005RevokeRoutinePrivilegeFactory extends SqlServer2005GrantRoutinePrivilegeFactory {
	@Override protected boolean forceRevoke() { return true; }
}
