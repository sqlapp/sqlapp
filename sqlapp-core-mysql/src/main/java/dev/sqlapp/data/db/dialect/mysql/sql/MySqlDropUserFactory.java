/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.sql;

public class MySqlDropUserFactory extends MySqlCreateUserFactory {
	@Override
	protected boolean isCreate() {
		return false;
	}
}
