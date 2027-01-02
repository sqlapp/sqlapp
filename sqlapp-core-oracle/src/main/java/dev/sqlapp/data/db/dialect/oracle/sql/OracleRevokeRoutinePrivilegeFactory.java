package dev.sqlapp.data.db.dialect.oracle.sql;

public class OracleRevokeRoutinePrivilegeFactory extends OracleGrantRoutinePrivilegeFactory {
	@Override
	protected boolean isGrant() {
		return false;
	}
}
