/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.schemas.Principal;
import dev.sqlapp.data.schemas.Role;

/** Shared native grantee validation for MariaDB privilege factories. */
final class MariadbPrivilegeGrantee {
	private MariadbPrivilegeGrantee() {
	}

	static String sql(final Dialect dialect, final String name, final Principal<?> principal, final String kind) {
		if (kind != null && !"ROLE".equals(kind) && !"USER".equals(kind))
			throw new IllegalArgumentException("MariaDB privilege GRANTEE_KIND must be USER or ROLE");
		if ("USER".equals(kind) && principal instanceof Role)
			throw new IllegalArgumentException("MariaDB privilege USER kind conflicts with a Role grantee");
		if ("ROLE".equals(kind) || principal instanceof Role) {
			if (dialect.getCatalogReader().getRoleReader() == null)
				throw new IllegalArgumentException("MariaDB privileges for roles require MariaDB 10.0.5 or later");
			if (name == null || name.isBlank())
				throw new IllegalArgumentException("MariaDB privilege requires a role name");
			return dialect.quoteIdentifier(name);
		}
		return MySqlAccount.sql(name);
	}
}
