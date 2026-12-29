/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlGrantColumnPrivilegeFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.ColumnPrivilege;

/** Column grants preserve MariaDB's table-wide grant-option semantics. */
public class MariadbGrantColumnPrivilegeFactory extends MySqlGrantColumnPrivilegeFactory {
	@Override
	protected String granteeSql(final ColumnPrivilege obj) {
		return MariadbPrivilegeGrantee.sql(getDialect(), obj.getGranteeName(), obj.getGrantee(),
				obj.getSpecifics().get("GRANTEE_KIND"));
	}

	@Override
	public List<SqlOperation> createSql(final ColumnPrivilege obj) {
		final var result = super.createSql(obj);
		if (isGrant() && obj.isGrantable()) {
			final var operation = result.getFirst();
			operation.setSqlText("-- WARNING: MariaDB stores column WITH GRANT OPTION at table scope.\n" + operation.getSqlText());
		}
		return result;
	}
}
