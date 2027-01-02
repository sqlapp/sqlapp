/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

public class ClickHouseRevokeObjectPrivilegeFactory extends ClickHouseGrantObjectPrivilegeFactory {
	@Override
	protected boolean forceRevoke() { return true; }
}
