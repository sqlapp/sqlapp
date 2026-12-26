/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Rule;

/**
 * DROP RULE for PostgreSQL: a rule belongs to its table or view,
 * {@code DROP RULE name ON schema.table}.
 */
public class PostgresDropRuleFactory extends AbstractDropNamedObjectFactory<Rule, PostgresSqlBuilder> {

	@Override
	protected void addDropObject(final Rule obj, final PostgresSqlBuilder builder) {
		builder._add("DROP RULE ")._add(PostgresSecuritySql.quote(obj.getName()))._add(" ON ")
				._add(PostgresCreateRuleFactory.table(obj, getOptions().isDecorateSchemaName()));
	}
}
