/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.sql;

import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdPrivilege;
import dev.sqlapp.data.db.dialect.firebird.util.FirebirdSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ColumnPrivilege;

public class FirebirdGrantColumnPrivilegeFactory extends SimpleSqlFactory<ColumnPrivilege, FirebirdSqlBuilder> {
	protected boolean isGrant() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(ColumnPrivilege object) {
		FirebirdPrivilege.identifier(object.getColumnName(), "column name");
		String type = object.getSpecifics().getOrDefault(FirebirdPrivilege.OBJECT_TYPE, "TABLE");

		var builder = createSqlBuilder();
		var specifics = new java.util.HashMap<>(object.getSpecifics());
		if (!specifics.containsKey(FirebirdPrivilege.GRANTEE_TYPE)
				&& object.getGrantee() instanceof dev.sqlapp.data.schemas.Role)
			specifics.put(FirebirdPrivilege.GRANTEE_TYPE, "ROLE");
		FirebirdPrivilege.append(isGrant(), type, object.getPrivilege(), object.getObjectName(), object.getColumnName(),
				object.getSchemaName(), object.getGranteeName(), object.getGrantorName(), object.isGrantable(),
				object.getState(), specifics, builder);
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, isGrant() ? SqlType.GRANT : SqlType.REVOKE, object);
		return result;
	}
}
