/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropNamedObjectFactory;
import dev.sqlapp.data.schemas.Type;

/** Drops the explicitly selected type; dependent objects are never cascaded. */
public class SqlServer2008DropTypeFactory extends AbstractDropNamedObjectFactory<Type, SqlServerSqlBuilder> {
	@Override protected void addDropObject(Type type, SqlServerSqlBuilder builder) {
		SqlServerPrincipalNames.quote(type.getName(), "type name");
		builder.setForceQuoteNames(true);
		builder._add("DROP TYPE ").name(type, getOptions().isDecorateSchemaName());
	}
}
