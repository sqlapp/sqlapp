/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlGrantRoutinePrivilegeFactory;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoutinePrivilege;

/** Reuses MySQL privilege validation and quoting, with MariaDB's hostless roles. */
public class MariadbGrantRoutinePrivilegeFactory extends MySqlGrantRoutinePrivilegeFactory {
	@Override
	protected String granteeSql(final RoutinePrivilege obj) {
		final String kind = obj.getSpecifics().get("GRANTEE_KIND");
		if (kind != null && !"ROLE".equals(kind) && !"USER".equals(kind))
			throw new IllegalArgumentException("MariaDB routine privilege GRANTEE_KIND must be USER or ROLE");
		if ("USER".equals(kind) && obj.getGrantee() instanceof Role)
			throw new IllegalArgumentException("MariaDB routine privilege USER kind conflicts with a Role grantee");
		if ("ROLE".equals(kind) || obj.getGrantee() instanceof Role) {
			if (getDialect().getCatalogReader().getRoleReader() == null)
				throw new IllegalArgumentException("MariaDB routine privileges for roles require MariaDB 10.0.5 or later");
			if (obj.getGranteeName() == null || obj.getGranteeName().isBlank())
				throw new IllegalArgumentException("MariaDB routine privilege requires a role name");
			return getDialect().quoteIdentifier(obj.getGranteeName());
		}
		return super.granteeSql(obj);
	}
}
