/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Role;

/** Complete definitions retain role settings; authored roles can use a name alone. */
public class ClickHouseCreateRoleFactory extends SimpleSqlFactory<Role, ClickHouseSqlBuilder> {
	protected boolean create() { return true; }

	@Override
	public List<SqlOperation> createSql(Role role) {
		if (role.getName() == null || role.getName().isBlank())
			throw new IllegalArgumentException("ClickHouse role name is required");
		if (create() && role.isGrantable())
			throw new UnsupportedOperationException("ClickHouse ADMIN OPTION belongs to a role membership");
		var sql = createSqlBuilder();
		if (create() && role.getDefinition() != null && !role.getDefinition().isEmpty())
			sql._add(String.join(System.lineSeparator(), role.getDefinition()));
		else
			sql._add(create() ? "CREATE ROLE " : "DROP ROLE ").name(role.getName());
		return List.of(createOperation(sql.toString(), create() ? SqlType.CREATE : SqlType.DROP, role));
	}
}
