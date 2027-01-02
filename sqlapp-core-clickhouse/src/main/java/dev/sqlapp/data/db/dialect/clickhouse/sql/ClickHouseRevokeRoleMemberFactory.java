/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

public class ClickHouseRevokeRoleMemberFactory extends ClickHouseGrantRoleMemberFactory {
	@Override
	protected boolean grant() { return false; }
}
