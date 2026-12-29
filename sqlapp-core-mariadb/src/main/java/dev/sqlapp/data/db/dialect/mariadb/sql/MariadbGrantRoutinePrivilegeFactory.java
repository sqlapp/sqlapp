/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlGrantRoutinePrivilegeFactory;
import dev.sqlapp.data.schemas.RoutinePrivilege;

/** Reuses MySQL privilege validation and quoting, with MariaDB's hostless roles. */
public class MariadbGrantRoutinePrivilegeFactory extends MySqlGrantRoutinePrivilegeFactory {
	@Override
	protected String granteeSql(final RoutinePrivilege obj) {
		return MariadbPrivilegeGrantee.sql(getDialect(), obj.getGranteeName(), obj.getGrantee(),
				obj.getSpecifics().get("GRANTEE_KIND"));
	}
}
