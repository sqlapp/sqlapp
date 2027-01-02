/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import java.util.Map;
import dev.sqlapp.data.schemas.PrivilegeState;

final class ClickHousePrivilegeSql {
	private ClickHousePrivilegeSql() { }

	static boolean grant(PrivilegeState state) {
		if (state == PrivilegeState.Deny)
			throw new IllegalArgumentException("ClickHouse uses partial REVOKE, not DENY");
		return state != PrivilegeState.Revoke;
	}

	static void build(ClickHouseSqlBuilder sql, String action, String database, String table, String column,
			String grantee, boolean grantable, Map<String, String> specifics, boolean grant) {
		if ("1".equals(specifics.get("clickhouse.is_wildcard"))
				|| "1".equals(specifics.get("clickhouse.is_obsolete"))
				|| specifics.get("clickhouse.access_object") != null && !specifics.get("clickhouse.access_object").isBlank())
			throw new UnsupportedOperationException("ClickHouse prefix, obsolete or parameterized grants require explicit native SQL");
		if (action == null || !action.matches("[A-Za-z][A-Za-z0-9_]*( [A-Za-z][A-Za-z0-9_]*)*"))
			throw new IllegalArgumentException("Invalid ClickHouse access type: " + action);
		if (grantee == null || grantee.isBlank())
			throw new IllegalArgumentException("ClickHouse privilege requires a grantee");
		sql._add(grant ? "GRANT " : grantable ? "REVOKE GRANT OPTION FOR " : "REVOKE ")._add(action);
		if (column != null)
			sql._add("(").name(column)._add(")");
		sql._add(" ON ");
		component(sql, database, specifics.get("clickhouse.database_wildcard"));
		sql._add(".");
		component(sql, table, specifics.get("clickhouse.table_wildcard"));
		sql._add(grant ? " TO " : " FROM ").name(grantee);
		if (grant && grantable)
			sql._add(" WITH GRANT OPTION");
	}

	private static void component(ClickHouseSqlBuilder sql, String name, String wildcard) {
		if ("1".equals(wildcard)) {
			if (name != null)
				throw new IllegalArgumentException("ClickHouse wildcard conflicts with an explicit object name");
			sql._add("*");
		} else {
			if (name == null || name.isBlank())
				throw new IllegalArgumentException("ClickHouse privilege requires a database/table or an explicit wildcard specific");
			sql.name(name);
		}
	}
}
