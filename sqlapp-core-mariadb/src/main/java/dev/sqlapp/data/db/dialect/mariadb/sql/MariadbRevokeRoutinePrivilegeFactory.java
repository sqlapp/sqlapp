/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

public class MariadbRevokeRoutinePrivilegeFactory extends MariadbGrantRoutinePrivilegeFactory {
	@Override
	protected boolean isGrant() {
		return false;
	}
}
