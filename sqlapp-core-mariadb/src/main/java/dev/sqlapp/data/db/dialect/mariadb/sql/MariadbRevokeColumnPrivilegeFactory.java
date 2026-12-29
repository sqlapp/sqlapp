/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

public class MariadbRevokeColumnPrivilegeFactory extends MariadbGrantColumnPrivilegeFactory {
	@Override
	protected boolean isGrant() {
		return false;
	}
}
