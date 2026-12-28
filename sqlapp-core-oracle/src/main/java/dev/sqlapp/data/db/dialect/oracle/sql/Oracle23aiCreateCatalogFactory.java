/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.sql;

import java.util.List;
import dev.sqlapp.data.db.sql.CreateCatalogFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.AbstractDbObjectCollection;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaObjectProperties;

/** Catalog creation with domain ordering across Oracle schemas. */
public class Oracle23aiCreateCatalogFactory extends CreateCatalogFactory {

	@Override
	protected void addCreateDbObjectCollection(String property, AbstractDbObjectCollection<?> collection,
			List<SqlOperation> result) {
		if (SchemaObjectProperties.SCHEMAS.getLabel().equals(property) && !collection.isEmpty()) {
			var schemas = collection.stream().map(Schema.class::cast).toList();
			var factory = getSqlFactoryRegistry().getSqlFactory(schemas.get(0), SqlType.CREATE);
			if (schemas.stream().anyMatch(schema -> !schema.getDomains().isEmpty())
					&& factory instanceof Oracle23aiCreateSchemaFactory oracleFactory) {
				result.addAll(oracleFactory.createSchemas(schemas));
				return;
			}
		}
		super.addCreateDbObjectCollection(property, collection, result);
	}
}
