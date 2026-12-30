/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

public class MariadbDropRoleFactory extends MariadbCreateRoleFactory {
	@Override
	protected boolean isCreate() {
		return false;
	}
}
