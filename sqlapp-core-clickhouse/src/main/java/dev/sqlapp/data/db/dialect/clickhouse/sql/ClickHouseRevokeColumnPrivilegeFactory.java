/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

public class ClickHouseRevokeColumnPrivilegeFactory extends ClickHouseGrantColumnPrivilegeFactory {
	@Override
	protected boolean forceRevoke() { return true; }
}
