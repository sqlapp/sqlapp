/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseDefaultRoles;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.data.schemas.DbObjectDifference;

/** Explicitly replaces the complete default-role selection on an existing user. */
public class ClickHouseAlterUserFactory extends SimpleSqlFactory<User, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		throw new UnsupportedOperationException("ClickHouse default-role ALTER requires an explicit User with a complete selection");
	}
	@Override
	public List<SqlOperation> createSql(User user) {
		if (user.getPassword() != null || user.isAdmin() || user.getLockedAt() != null || user.getExpiredAt() != null
				|| user.getLoginUserName() != null || user.getDefaultSchemaName() != null
				|| user.getRemarks() != null && !user.getRemarks().isEmpty()
				|| user.getDefinition() != null && !user.getDefinition().isEmpty())
			throw new UnsupportedOperationException("ClickHouse User ALTER supports only the complete default-role selection");
		for (String key : user.getSpecifics().keySet())
			if (!key.equals(ClickHouseDefaultRoles.SPECIFICS_KEY) && !key.equals("clickhouse.storage"))
				throw new UnsupportedOperationException("User ALTER cannot apply account property " + key);
		var selection = ClickHouseDefaultRoles.get(user).orElseThrow(
				() -> new IllegalArgumentException("Set a complete ClickHouseDefaultRoles selection before User ALTER"));
		return List.of(createOperation(ClickHouseDefaultRoleSql.sql(getDialect(), user, selection), SqlType.ALTER, user));
	}
}
