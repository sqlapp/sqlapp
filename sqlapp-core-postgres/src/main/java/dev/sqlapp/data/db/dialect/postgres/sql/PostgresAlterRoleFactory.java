/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;

import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Role;

/** ALTER ROLE for the attributes, settings, comment and name that changed. */
public class PostgresAlterRoleFactory extends AbstractPostgresPrincipalFactory<Role> {
	/** The statement depends on what changed, so a single object is not enough. */
	@Override
	public List<SqlOperation> createSql(final Role obj) {
		throw new UnsupportedOperationException(
				"ALTER of " + obj.getName() + " requires a difference: createSql(original.diff(target))");
	}

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		final Role original = difference.getOriginal(Role.class);
		final Role target = difference.getTarget(Role.class);
		return alter(target, original.getName(), target.getName(), original.getSpecifics(), target.getSpecifics(),
				false, null, null, original.getRemarks(), target.getRemarks());
	}
}
