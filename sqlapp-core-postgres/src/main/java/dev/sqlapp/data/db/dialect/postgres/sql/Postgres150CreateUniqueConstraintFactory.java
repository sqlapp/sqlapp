package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.UniqueConstraint;

/** PostgreSQL 15 UNIQUE NULLS NOT DISTINCT constraints. */
public class Postgres150CreateUniqueConstraintFactory extends Postgres110CreateUniqueConstraintFactory {
	@Override
	protected void addOption(UniqueConstraint constraint, PostgresSqlBuilder builder) {
		PostgresConstraintOptions.appendNullsNotDistinct(constraint, builder);
	}
}
