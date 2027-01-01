/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Rule;

/** Drop the rule without implicitly unbinding columns or alias types. */
public class SqlServer2005DropRuleFactory extends AbstractDropNamedObjectFactory<Rule, SqlServerSqlBuilder> {

	@Override
	protected void addDropObject(final Rule obj, final SqlServerSqlBuilder builder) {
		if (obj.getName() == null || obj.getName().isBlank())
			throw new IllegalArgumentException("SQL Server rule name is required");
		builder.setForceQuoteNames(true);
		builder.drop()._add(" RULE").name(obj, getOptions().isDecorateSchemaName());
	}
}
