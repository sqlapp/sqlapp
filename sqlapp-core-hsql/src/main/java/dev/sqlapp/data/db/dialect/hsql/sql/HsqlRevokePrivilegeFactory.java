/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.sql;

public class HsqlRevokePrivilegeFactory extends HsqlGrantPrivilegeFactory {
	@Override
	protected boolean isGrant() {
		return false;
	}
}
