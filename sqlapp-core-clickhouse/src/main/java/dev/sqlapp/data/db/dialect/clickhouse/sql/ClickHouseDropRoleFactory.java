/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

public class ClickHouseDropRoleFactory extends ClickHouseCreateRoleFactory {
	@Override
	protected boolean create() { return false; }
}
