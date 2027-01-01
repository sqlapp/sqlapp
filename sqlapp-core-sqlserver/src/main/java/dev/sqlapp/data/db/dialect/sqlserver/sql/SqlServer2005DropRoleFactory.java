/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

/** Does not remove members or owned securables; native errors are preserved. */
public class SqlServer2005DropRoleFactory extends SqlServer2005CreateRoleFactory {
	@Override protected boolean isCreate() { return false; }
}
