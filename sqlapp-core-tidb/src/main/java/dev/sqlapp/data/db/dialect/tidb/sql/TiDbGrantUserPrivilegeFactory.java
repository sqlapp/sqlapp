/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import java.util.Set;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlGrantUserPrivilegeFactory;

/** Global static privileges supported by TiDB 7.5 and 8.x. */
public class TiDbGrantUserPrivilegeFactory extends MySqlGrantUserPrivilegeFactory {
	private static final Set<String> GLOBAL_PRIVILEGES = Set.of("CREATE USER", "CREATE ROLE", "DROP ROLE",
			"PROCESS", "RELOAD", "SHOW DATABASES", "SUPER", "USAGE",
			"ROLE_ADMIN", "SYSTEM_VARIABLES_ADMIN", "CONNECTION_ADMIN");

	@Override
	protected boolean supportsPrivilege(String privilege) {
		return GLOBAL_PRIVILEGES.contains(privilege)
				|| (!"TRIGGER".equals(privilege) && TABLE_PRIVILEGES.contains(privilege));
	}

	public static final class Revoke extends TiDbGrantUserPrivilegeFactory {
		@Override
		protected boolean isGrant() {
			return false;
		}
	}
}
