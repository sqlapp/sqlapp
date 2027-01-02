/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.UniqueConstraint;

/** PostgreSQL 9.0 introduced deferrable PRIMARY KEY and UNIQUE constraints. */
public class Postgres90CreateUniqueConstraintFactory extends PostgresCreateUniqueConstraintFactory {
	@Override
	protected void addDeferrability(UniqueConstraint constraint, PostgresSqlBuilder builder) {
		PostgresConstraintOptions.appendFillFactor(constraint, builder);
		PostgresConstraintOptions.appendDeferrability(constraint, builder);
	}
}
