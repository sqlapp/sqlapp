/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Synonym;

/** Quote raw names, including reserved words and literal bracket characters. */
public class SqlServer2005DropSynonymFactory extends AbstractDropNamedObjectFactory<Synonym, SqlServerSqlBuilder> {
	@Override
	protected void addDropObject(final Synonym obj, final SqlServerSqlBuilder builder) {
		if (obj.getName() == null || obj.getName().isBlank())
			throw new IllegalArgumentException("SQL Server synonym name is required");
		builder.setForceQuoteNames(true);
		builder.drop().synonym().name(obj, getOptions().isDecorateSchemaName());
	}
}
