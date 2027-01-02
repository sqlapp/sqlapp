/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.hsql.HsqlDdlDependencies;
import dev.sqlapp.data.db.sql.CreateCatalogFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Catalog;
import java.util.ArrayList;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.stream.Collectors;
import dev.sqlapp.data.schemas.AbstractDbObject;
import dev.sqlapp.data.schemas.AbstractDbObjectCollection;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.properties.GrantorNameProperty;
import dev.sqlapp.data.schemas.properties.SchemaNameProperty;
import dev.sqlapp.data.db.dialect.hsql.HsqlTextTableSources;
import dev.sqlapp.data.db.dialect.hsql.HsqlTextTableSources.Source;
import dev.sqlapp.data.db.sql.SqlType;

public class HsqlCreateCatalogFactory extends CreateCatalogFactory {
	private static final String SYSTEM_GRANTOR = "_SYSTEM";

	/**
	 * Metadata schemas, the privileges on their objects, and the privileges that an
	 * owner has without a GRANT, which HSQLDB reports with the grantor _SYSTEM.
	 */
	@Override
	protected boolean isSystemObject(final AbstractDbObject<?> object) {
		if (object instanceof GrantorNameProperty<?> granted && SYSTEM_GRANTOR.equals(granted.getGrantorName())) {
			return true;
		}
		final String schema = object instanceof Schema value ? value.getName()
				: object instanceof SchemaNameProperty<?> privilege ? privilege.getSchemaName() : null;
		return schema != null && getDialect().getCatalogReader().getSchemaReader().isSystemSchema(schema);
	}

	@Override
	protected java.util.Set<String> getCreateCollectionOrder() {
		var order = new java.util.LinkedHashSet<>(super.getCreateCollectionOrder());
		order.add(dev.sqlapp.data.schemas.SchemaObjectProperties.ROUTINE_PRIVILEGES.getLabel());
		return order;
	}

	@Override
	public List<SqlOperation> createSql(Catalog catalog) {
		return createSql(catalog, Map.of());
	}

	public List<SqlOperation> createSql(Catalog catalog, Map<String, Source> bindings) {
		HsqlTextTableSources.validateBindings(bindings,
				catalog.getSchemas().stream().flatMap(s -> s.getTables().stream()).filter(HsqlTextTableSources::isText)
						.map(HsqlTextTableSources::id).collect(Collectors.toSet()));
		var operations = new ArrayList<SqlOperation>();
		var initialSchemas = new ArrayList<SqlOperation>();
		var values = catalog.toMap();
		var schemas = catalog.getSchemas().stream().filter(schema -> !isSystemObject(schema)).toList();
		for (String property : getCreateCollectionOrder()) {
			if ("schemas".equals(property)) {
				for (var schema : schemas) {
					var selected = new LinkedHashMap<String, Source>();
					for (var table : schema.getTables()) {
						String id = HsqlTextTableSources.id(table);
						if (bindings.containsKey(id))
							selected.put(id, bindings.get(id));
					}
					dev.sqlapp.data.db.sql.SqlFactory<dev.sqlapp.data.schemas.Schema> factory = getSqlFactoryRegistry()
							.getSqlFactory(schema, SqlType.CREATE);
					if (factory.getClass() == HsqlCreateSchemaFactory.class
							&& factory instanceof HsqlCreateSchemaFactory hsql) {
						operations.addAll(hsql.collectSql(schema, selected));
					} else if (factory instanceof HsqlCreateSchemaFactory hsql) {
						operations.addAll(hsql.createSql(schema, selected));
					} else {
						if (!selected.isEmpty())
							throw new IllegalArgumentException(
									"Custom schema factory must support explicit HSQLDB text sources");
						operations.addAll(factory.createSql(schema));
					}
				}
			} else if ("users".equals(property)) {
				// Users without a password, as metadata gives them, must already exist.
				for (var user : catalog.getUsers()) {
					if (user.getPassword() != null) {
						for (SqlOperation operation : getSqlFactoryRegistry().createSql(user, SqlType.CREATE)) {
							(operation.getSqlType() == SqlType.ALTER ? initialSchemas : operations).add(operation);
						}
					}
				}
			} else if (values.get(property) instanceof AbstractDbObjectCollection<?> collection) {
				addCreateDbObjectCollection(property, collection, operations);
			}
		}
		var ordered = new ArrayList<SqlOperation>(
				HsqlDdlDependencies.order(operations, schemas, getSqlFactoryRegistry()));
		ordered.addAll(initialSchemas);
		return ordered;
	}
}
