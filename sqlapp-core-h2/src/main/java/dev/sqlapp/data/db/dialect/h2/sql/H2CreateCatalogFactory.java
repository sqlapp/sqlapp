/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import java.util.List;

import dev.sqlapp.data.db.sql.CreateCatalogFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.AbstractDbObject;
import dev.sqlapp.data.schemas.AbstractDbObjectCollection;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.properties.SchemaNameProperty;
import dev.sqlapp.data.schemas.User;

/**
 * Users without a password, as metadata gives them, are left out and must
 * already exist.
 */
public class H2CreateCatalogFactory extends CreateCatalogFactory {
	/** Metadata schemas, and the privileges on their objects. */
	@Override
	protected boolean isSystemObject(final AbstractDbObject<?> object) {
		final String schema = object instanceof Schema value ? value.getName()
				: object instanceof SchemaNameProperty<?> privilege ? privilege.getSchemaName() : null;
		return schema != null && getDialect().getCatalogReader().getSchemaReader().isSystemSchema(schema);
	}

	@Override
	protected void addCreateDbObjectCollection(String propertyName, AbstractDbObjectCollection<?> sc,
			List<SqlOperation> sqlList) {
		if ("schemas".equals(propertyName) && !sc.isEmpty() && getSqlFactoryRegistry().getSqlFactory(
				(Schema) sc.iterator().next(), SqlType.CREATE) instanceof H2CreateSchemaFactory factory) {
			sqlList.addAll(factory.createSchemas(
					sc.stream().map(Schema.class::cast).filter(schema -> !isSystemObject(schema)).toList()));
			return;
		}
		if (!"users".equals(propertyName)) {
			super.addCreateDbObjectCollection(propertyName, sc, sqlList);
			return;
		}
		for (Object object : sc) {
			if (object instanceof User user && user.getPassword() != null)
				sqlList.addAll(getSqlFactoryRegistry().createSql(user, SqlType.CREATE));
		}
	}
}
