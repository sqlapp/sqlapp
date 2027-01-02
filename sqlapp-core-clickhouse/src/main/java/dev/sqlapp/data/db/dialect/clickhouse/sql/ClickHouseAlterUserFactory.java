/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseUserHosts;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseDefaultRoles;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.data.schemas.DbObjectDifference;

/** Applies explicit host/database options and complete default-role selections. */
public class ClickHouseAlterUserFactory extends SimpleSqlFactory<User, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		throw new UnsupportedOperationException("ClickHouse default-role ALTER requires an explicit User with a complete selection");
	}
	@Override
	public List<SqlOperation> createSql(User user) {
		if (user.getPassword() != null || user.isAdmin() || user.getLockedAt() != null || user.getExpiredAt() != null
				|| user.getLoginUserName() != null
				|| user.getRemarks() != null && !user.getRemarks().isEmpty()
				|| user.getDefinition() != null && !user.getDefinition().isEmpty())
			throw new UnsupportedOperationException("ClickHouse User ALTER supports default roles, hosts and default database");
		for (String key : user.getSpecifics().keySet())
			if (!key.equals(ClickHouseDefaultRoles.SPECIFICS_KEY) && !key.equals("clickhouse.storage")
					&& !key.equals(ClickHouseUserHosts.SPECIFICS_KEY) && !key.equals("clickhouse.host"))
				throw new UnsupportedOperationException("User ALTER cannot apply account property " + key);
		var selection = ClickHouseDefaultRoles.get(user);
		var result = new ArrayList<SqlOperation>();
		if (user.getSpecifics().containsKey(ClickHouseUserHosts.SPECIFICS_KEY) || user.getSpecifics().containsKey("clickhouse.host")
				|| user.getDefaultSchemaName() != null) {
			ClickHouseCreateUserFactory.validateName(user);
			var sql = createSqlBuilder()._add("ALTER USER ").name(user.getName());
			if (user.getSpecifics().containsKey(ClickHouseUserHosts.SPECIFICS_KEY) || user.getSpecifics().containsKey("clickhouse.host"))
				ClickHouseCreateUserFactory.appendHosts(sql, user);
			if (user.getDefaultSchemaName() != null) {
				if (user.getDefaultSchemaName().isBlank())
					throw new IllegalArgumentException("ClickHouse default database must be nonblank");
				sql._add(" DEFAULT DATABASE ").name(user.getDefaultSchemaName());
			}
			result.add(createOperation(sql.toString(), SqlType.ALTER, user));
		}
		selection.ifPresent(value -> result.add(createOperation(ClickHouseDefaultRoleSql.sql(getDialect(), user, value), SqlType.ALTER, user)));
		if (result.isEmpty())
			throw new IllegalArgumentException("Set default roles, hosts or a default database before User ALTER");
		return result;
	}
}
