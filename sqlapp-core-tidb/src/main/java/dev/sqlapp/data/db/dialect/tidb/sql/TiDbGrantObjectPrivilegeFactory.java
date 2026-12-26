/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlGrantObjectPrivilegeFactory;

/** TiDB has no triggers; do not generate grants for an unsupported object kind. */
public class TiDbGrantObjectPrivilegeFactory extends MySqlGrantObjectPrivilegeFactory {
	@Override
	protected boolean supportsPrivilege(String privilege) {
		return !"TRIGGER".equals(privilege) && super.supportsPrivilege(privilege);
	}

	/** The same privilege validation also applies to revocation. */
	public static final class Revoke extends TiDbGrantObjectPrivilegeFactory {
		@Override
		protected boolean isGrant() {
			return false;
		}
	}
}
