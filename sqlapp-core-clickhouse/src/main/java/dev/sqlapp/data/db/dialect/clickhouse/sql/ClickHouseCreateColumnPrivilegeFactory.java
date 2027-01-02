/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import dev.sqlapp.data.schemas.PrivilegeState;

/** CREATE replays the recorded grant or partial revocation state. */
public class ClickHouseCreateColumnPrivilegeFactory extends ClickHouseGrantColumnPrivilegeFactory {
	@Override
	protected boolean grant(PrivilegeState state) { return ClickHousePrivilegeSql.grant(state); }
}
