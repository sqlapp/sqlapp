/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.sql.CreateSchemaFactory;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.AbstractSchemaObjectCollection;
import dev.sqlapp.data.schemas.DbCommonObject;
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

	/**
	 * Creates all schemas first and then the objects of all schemas by kind, because
	 * a foreign key or a view can use a table of any schema.
	 */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	List<SqlOperation> createSchemas(final List<Schema> schemas) {
		final List<SqlOperation> result = new ArrayList<>();
		schemas.forEach(schema -> addCreateSchema(schema, result));
		for (final String property : getCreateCollectionOrder()) {
			final List<Object> objects = new ArrayList<>();
			for (final Schema schema : schemas) {
				if (schema.toMap().get(property) instanceof AbstractSchemaObjectCollection<?> collection) {
					objects.addAll(collection);
				}
			}
			if (!objects.isEmpty()) {
				final SqlFactory factory = getSqlFactoryRegistry().getSqlFactory((DbCommonObject) objects.getFirst(),
						SqlType.CREATE);
				result.addAll(factory.createSql(objects));
			}
		}
		return result;
	}
}
