/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlGrantRoutinePrivilegeFactory;
import dev.sqlapp.data.schemas.RoutinePrivilege;

/** Reuses MySQL privilege validation and quoting, with MariaDB's hostless roles. */
public class MariadbGrantRoutinePrivilegeFactory extends MySqlGrantRoutinePrivilegeFactory {
	@Override
	protected boolean supportsRoutineKind(String kind) {
		return super.supportsRoutineKind(kind) || getDialect() instanceof dev.sqlapp.data.db.dialect.mariadb.Mariadb10_35
				&& ("PACKAGE".equalsIgnoreCase(kind) || "PACKAGE BODY".equalsIgnoreCase(kind));
	}

	@Override
	public java.util.List<dev.sqlapp.data.db.sql.SqlOperation> createSql(RoutinePrivilege object) {
		if("ORPHAN".equals(object.getSpecifics().get("mariadb_package_grant_resolution")))
			throw new IllegalArgumentException("Package grant has no unambiguous native object; inspect the retained raw catalog identity before replay");
		return super.createSql(object);
	}

	@Override
	protected String granteeSql(final RoutinePrivilege obj) {
		return MariadbPrivilegeGrantee.sql(getDialect(), obj.getGranteeName(), obj.getGrantee(),
				obj.getSpecifics().get("GRANTEE_KIND"));
	}
}
