/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

public class FirebirdRevokeObjectPrivilegeFactory extends FirebirdGrantObjectPrivilegeFactory {
	@Override
	protected boolean isGrant() {
		return false;
	}
}
