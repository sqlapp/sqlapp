/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import dev.sqlapp.data.schemas.Rule;

/** Replay the complete CREATE RULE retained by sys.sql_modules. */
public class SqlServer2005CreateRuleFactory extends AbstractCreateNamedObjectFactory<Rule, SqlServerSqlBuilder> {

	@Override
	protected void addCreateObject(final Rule obj, final SqlServerSqlBuilder builder) {
		final String definition = toString(obj.getDefinition());
		if (definition == null || definition.isBlank())
			throw new IllegalArgumentException("SQL Server CREATE RULE requires the complete statement in definition: " + obj.getName());
		builder._add(definition);
	}
}
