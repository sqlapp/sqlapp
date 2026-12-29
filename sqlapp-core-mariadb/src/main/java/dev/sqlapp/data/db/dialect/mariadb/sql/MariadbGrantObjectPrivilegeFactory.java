/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import dev.sqlapp.data.db.dialect.mariadb.Mariadb10_30;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlGrantObjectPrivilegeFactory;
import dev.sqlapp.data.schemas.ObjectPrivilege;

/** Explicit MariaDB table/view grants using the shared scope and state validators. */
public class MariadbGrantObjectPrivilegeFactory extends MySqlGrantObjectPrivilegeFactory {
	@Override
	protected boolean supportsPrivilege(final String privilege) {
		return super.supportsPrivilege(privilege) || getDialect() instanceof Mariadb10_30
				&& "DELETE HISTORY".equals(privilege);
	}

	@Override
	protected String granteeSql(final ObjectPrivilege obj) {
		return MariadbPrivilegeGrantee.sql(getDialect(), obj.getGranteeName(), obj.getGrantee(),
				obj.getSpecifics().get("GRANTEE_KIND"));
	}
}
