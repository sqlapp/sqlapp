/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

/** Removes only the database user; owned securables and logins are preserved. */
public class SqlServer2005DropUserFactory extends SqlServer2005CreateUserFactory {
	@Override protected boolean isCreate() { return false; }
}
