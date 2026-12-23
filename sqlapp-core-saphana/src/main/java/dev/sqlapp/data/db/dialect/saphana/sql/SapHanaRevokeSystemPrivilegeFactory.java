/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

public class SapHanaRevokeSystemPrivilegeFactory extends SapHanaGrantSystemPrivilegeFactory {
	@Override
	protected boolean grant() {
		return false;
	}
}
