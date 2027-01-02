/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseDefaultRoles;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseUserHosts;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

/** Explicit password-authenticated users; authentication is never guessed. */
public class ClickHouseCreateUserFactory extends SimpleSqlFactory<User, ClickHouseSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(User user) {
		validateName(user);
		if (user.getPassword() == null || user.getPassword().isEmpty())
			throw new IllegalArgumentException("ClickHouse CREATE USER requires a password supplied with User.setPassword");
		if (user.isAdmin() || user.getLockedAt() != null || user.getExpiredAt() != null || user.getLoginUserName() != null
				|| user.getRemarks() != null && !user.getRemarks().isEmpty()
				|| user.getDefinition() != null && !user.getDefinition().isEmpty())
			throw new UnsupportedOperationException("ClickHouse modeled users support a password, host policy and default database; "
					+ "use explicit native SQL for other authentication or account policies");
		var defaults = ClickHouseDefaultRoles.get(user);
		if (defaults.isPresent() && (defaults.get().allGranted() || !defaults.get().roles().isEmpty()))
			throw new IllegalArgumentException("Create a complete Catalog to grant memberships before selecting default roles, "
					+ "or apply User ALTER after the grants");
		for (String key : user.getSpecifics().keySet())
			if (!key.equals("clickhouse.host") && !key.equals(ClickHouseDefaultRoles.SPECIFICS_KEY)
					&& !key.equals(ClickHouseUserHosts.SPECIFICS_KEY))
				throw new UnsupportedOperationException("ClickHouse user property " + key
						+ " is not a modeled creation option; identity-only exports cannot recreate account policies");
		var sql = createSqlBuilder()._add("CREATE USER ").name(user.getName())
				._add(" IDENTIFIED WITH sha256_password BY ").sqlChar(user.getPassword());
		appendHosts(sql, user);
		sql._add(" DEFAULT ROLE NONE");
		if (user.getDefaultSchemaName() != null) {
			if (user.getDefaultSchemaName().isBlank())
				throw new IllegalArgumentException("ClickHouse default database must be nonblank");
			sql._add(" DEFAULT DATABASE ").name(user.getDefaultSchemaName());
		}
		return List.of(createOperation(sql.toString(), SqlType.CREATE, user));
	}

	static void appendHosts(ClickHouseSqlBuilder sql, User user) {
		var hosts = ClickHouseUserHosts.get(user);
		if (hosts.isPresent() && user.getSpecifics().containsKey("clickhouse.host"))
			throw new IllegalArgumentException("Use either clickhouse.host or ClickHouseUserHosts");
		String host = user.getSpecifics().getOrDefault("clickhouse.host", "ANY");
		if (!Set.of("ANY", "LOCAL", "NONE").contains(host))
			throw new IllegalArgumentException("clickhouse.host must be ANY, LOCAL or NONE");
		sql._add(" HOST ");
		if (hosts.isEmpty()) {
			sql._add(host);
		} else {
			var clauses = new ArrayList<String>();
			var selected = hosts.get();
			for (var entry : List.of(java.util.Map.entry("IP", selected.ip()), java.util.Map.entry("NAME", selected.names()),
					java.util.Map.entry("REGEXP", selected.regexps())))
				for (String value : entry.getValue())
					clauses.add(entry.getKey() + " " + new ClickHouseSqlBuilder(sql.getDialect()).sqlChar(value));
			sql._add(clauses.isEmpty() ? "NONE" : String.join(", ", clauses));
		}
	}

	static void validateName(User user) {
		if (user.getName() == null || user.getName().isBlank())
			throw new IllegalArgumentException("ClickHouse user name is required");
	}
}
