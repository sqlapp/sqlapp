/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

public class SapHanaDropRoleFactory extends SapHanaCreateRoleFactory {
	@Override
	protected boolean create() {
		return false;
	}
}
