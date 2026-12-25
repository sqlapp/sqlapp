/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

public class Db2RevokeRoutinePrivilegeFactory extends Db2GrantRoutinePrivilegeFactory {
	@Override
	protected boolean isGrant() {
		return false;
	}
}
