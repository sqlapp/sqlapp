/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;

import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.User;

/**
 * ALTER ROLE for the attributes, settings, comment, name and password of a user
 * that changed. A password is written only when the target has another one.
 */
public class PostgresAlterUserFactory extends AbstractPostgresPrincipalFactory<User> {
	/** The statement depends on what changed, so a single object is not enough. */
	@Override
	public List<SqlOperation> createSql(final User obj) {
		throw new UnsupportedOperationException(
				"ALTER of " + obj.getName() + " requires a difference: createSql(original.diff(target))");
	}

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		final User original = difference.getOriginal(User.class);
		final User target = difference.getTarget(User.class);
		PostgresCreateUserFactory.checkSupported(target);
		return alter(target, original.getName(), target.getName(), original.getSpecifics(), target.getSpecifics(),
				true, original.getPassword(), target.getPassword(), original.getRemarks(), target.getRemarks());
	}
}
