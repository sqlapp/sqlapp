/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;

import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.User;

/**
 * CREATE USER, a role with LOGIN, with its settings and comment. The readers do
 * not read passwords, so PASSWORD is written only when the caller sets one.
 */
public class PostgresCreateUserFactory extends AbstractPostgresPrincipalFactory<User> {
	@Override
	public List<SqlOperation> createSql(final User user) {
		checkSupported(user);
		return create(user, "USER", user.getName(), user.getSpecifics(), true, user.getPassword(), user.getRemarks());
	}

	/** Rejects properties that would otherwise be lost without a message. */
	static void checkSupported(final User user) {
		if (user.isAdmin() || user.getLockedAt() != null || user.getExpiredAt() != null
				|| user.getLoginUserName() != null
				|| user.getDefaultSchemaName() != null && !user.getDefaultSchemaName().equals(user.getName())) {
			throw new IllegalArgumentException("User " + user.getName()
					+ ": admin, lockedAt, expiredAt, loginUserName and defaultSchemaName have no direct PostgreSQL form;"
					+ " use the specifics superuser, login, \"valid until\" and config");
		}
	}
}
