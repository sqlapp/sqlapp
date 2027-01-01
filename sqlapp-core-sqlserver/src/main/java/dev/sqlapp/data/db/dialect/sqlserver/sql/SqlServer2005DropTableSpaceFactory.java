/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

/** Native emptiness checks remain authoritative; no implicit file removal. */
public class SqlServer2005DropTableSpaceFactory extends SqlServer2005CreateTableSpaceFactory {
	@Override protected boolean isCreate() { return false; }
}
