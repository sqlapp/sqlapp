/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;

public class ClickHouseGrantObjectPrivilegeFactory extends SimpleSqlFactory<ObjectPrivilege, ClickHouseSqlBuilder> {
	protected boolean forceRevoke() { return false; }

	protected boolean grant(PrivilegeState state) {
		if (state != null && state != (forceRevoke() ? PrivilegeState.Revoke : PrivilegeState.Grant))
			throw new IllegalArgumentException("Privilege state conflicts with requested GRANT/REVOKE");
		return !forceRevoke();
	}

	@Override
	public List<SqlOperation> createSql(ObjectPrivilege privilege) {
		boolean grant = grant(privilege.getState());
		if (privilege.isHierarchy())
			throw new UnsupportedOperationException("ClickHouse has no WITH HIERARCHY OPTION");
		var sql = createSqlBuilder();
		ClickHousePrivilegeSql.build(sql, privilege.getPrivilege(), privilege.getSchemaName(), privilege.getObjectName(),
				null, privilege.getGranteeName(), privilege.isGrantable(), privilege.getSpecifics(), grant);
		return List.of(createOperation(sql.toString(), grant ? SqlType.GRANT : SqlType.REVOKE, privilege));
	}
}
