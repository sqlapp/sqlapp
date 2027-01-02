/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import dev.sqlapp.data.db.sql.CreateSchemaFactory;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.util.AbstractSqlBuilder;

/** CREATE SCHEMA. PUBLIC exists in every database. */
public class H2CreateSchemaFactory extends CreateSchemaFactory {
	@Override
	protected void addCreateObject(final Schema schema, final AbstractSqlBuilder<?> builder) {
		if (!"PUBLIC".equalsIgnoreCase(schema.getName())) {
			super.addCreateObject(schema, builder);
			return;
		}
		builder._add("CREATE SCHEMA IF NOT EXISTS ");
		builder.name(schema);
	}
}
