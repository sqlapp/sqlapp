/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouse2410;
import java.util.Map;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseAccessObjects;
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
		boolean prefix = flag(specifics, "clickhouse.is_wildcard");
		boolean databaseWildcard = flag(specifics, "clickhouse.database_wildcard");
		boolean tableWildcard = flag(specifics, "clickhouse.table_wildcard");
		if (prefix && !(sql.getDialect() instanceof ClickHouse2410))
			throw new UnsupportedOperationException("ClickHouse prefix grants require a 24.10 or later target dialect");
		boolean accessObject = ClickHouseAccessObjects.supports(action);
		if (flag(specifics, "clickhouse.is_obsolete")
				|| !accessObject && specifics.get("clickhouse.access_object") != null && !specifics.get("clickhouse.access_object").isBlank())
			throw new UnsupportedOperationException("ClickHouse obsolete or parameterized grants require explicit native SQL");
		if (prefix && (column != null || database == null && table == null))
			throw new IllegalArgumentException("ClickHouse prefix grants require a database/table prefix and cannot name columns");
		if (!accessObject && databaseWildcard && table != null)
			throw new IllegalArgumentException("ClickHouse cannot grant a named table across every database");
		if (action == null || !action.matches("[A-Za-z][A-Za-z0-9_]*( [A-Za-z][A-Za-z0-9_]*)*"))
			throw new IllegalArgumentException("Invalid ClickHouse access type: " + action);
		if (grantee == null || grantee.isBlank())
			throw new IllegalArgumentException("ClickHouse privilege requires a grantee");
		sql._add(grant ? "GRANT " : grantable ? "REVOKE GRANT OPTION FOR " : "REVOKE ")._add(action);
		if (column != null)
			sql._add("(").name(column)._add(")");
		sql._add(" ON ");
		if (accessObject) {
			if (database != null || column != null || prefix)
				throw new IllegalArgumentException("ClickHouse access-object grants have a single target and no database, column or prefix");
			String parameter = specifics.get("clickhouse.access_object");
			if (parameter != null && !parameter.equals(table))
				throw new IllegalArgumentException("ClickHouse access_object conflicts with objectName");
			component(sql, table, tableWildcard);
		} else {
			component(sql, database, databaseWildcard);
			if (prefix && table == null)
				sql._add("*");
			sql._add(".");
			component(sql, table, tableWildcard);
			if (prefix && table != null)
				sql._add("*");
		}
		sql._add(grant ? " TO " : " FROM ").name(grantee);
		if (grant && grantable)
			sql._add(" WITH GRANT OPTION");
	}

	private static boolean flag(Map<String, String> specifics, String key) {
		String value = specifics.get(key);
		if (value != null && !value.equals("0") && !value.equals("1"))
			throw new IllegalArgumentException(key + " must be 0 or 1");
		return "1".equals(value);
	}

	private static void component(ClickHouseSqlBuilder sql, String name, boolean wildcard) {
		if (wildcard) {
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
