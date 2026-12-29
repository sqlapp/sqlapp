/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.RoleMember;

/** Routine grants on MariaDB users and hostless roles, without enabling sequences. */
public class Mariadb10_00SqlFactoryRegistry extends MySqlSqlFactoryRegistry {
	public Mariadb10_00SqlFactoryRegistry(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(RoutinePrivilege.class, SqlType.GRANT, MariadbGrantRoutinePrivilegeFactory.class);
		registerSqlFactory(RoutinePrivilege.class, SqlType.REVOKE, MariadbRevokeRoutinePrivilegeFactory.class);
		if (getDialect().getCatalogReader().getRoleMemberReader() != null) {
			registerSqlFactory(RoleMember.class, SqlType.GRANT, MariadbGrantRoleMemberFactory.class);
			registerSqlFactory(RoleMember.class, SqlType.REVOKE, MariadbRevokeRoleMemberFactory.class);
		}
	}
}
