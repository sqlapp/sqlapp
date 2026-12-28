/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

public class FirebirdDropRoleFactory extends FirebirdCreateRoleFactory {
	@Override
	protected boolean isCreate() {
		return false;
	}
}
