/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.ColumnPrivilege;

/** Native privilege and membership grants, without enabling sequences. */
public class Mariadb10_00SqlFactoryRegistry extends MySqlSqlFactoryRegistry {
	public Mariadb10_00SqlFactoryRegistry(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(User.class, SqlType.CREATE, MariadbCreateUserFactory.class);
		registerSqlFactory(User.class, SqlType.DROP, MariadbDropUserFactory.class);
		registerSqlFactory(ObjectPrivilege.class, SqlType.GRANT, MariadbGrantObjectPrivilegeFactory.class);
		registerSqlFactory(ObjectPrivilege.class, SqlType.REVOKE, MariadbRevokeObjectPrivilegeFactory.class);
		registerSqlFactory(ColumnPrivilege.class, SqlType.GRANT, MariadbGrantColumnPrivilegeFactory.class);
		registerSqlFactory(ColumnPrivilege.class, SqlType.REVOKE, MariadbRevokeColumnPrivilegeFactory.class);
		registerSqlFactory(RoutinePrivilege.class, SqlType.GRANT, MariadbGrantRoutinePrivilegeFactory.class);
		registerSqlFactory(RoutinePrivilege.class, SqlType.REVOKE, MariadbRevokeRoutinePrivilegeFactory.class);
		if (getDialect().getCatalogReader().getRoleReader() != null) {
			registerSqlFactory(Role.class, SqlType.CREATE, MariadbCreateRoleFactory.class);
			registerSqlFactory(Role.class, SqlType.DROP, MariadbDropRoleFactory.class);
		}
		if (getDialect().getCatalogReader().getRoleMemberReader() != null) {
			registerSqlFactory(RoleMember.class, SqlType.GRANT, MariadbGrantRoleMemberFactory.class);
			registerSqlFactory(RoleMember.class, SqlType.REVOKE, MariadbRevokeRoleMemberFactory.class);
		}
	}
}
