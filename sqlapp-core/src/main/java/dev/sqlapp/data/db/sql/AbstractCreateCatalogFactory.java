/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.sql;

import static dev.sqlapp.util.CommonUtils.list;

import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.schemas.AbstractDbObject;
import dev.sqlapp.data.schemas.AbstractDbObjectCollection;
import dev.sqlapp.data.schemas.AbstractSchemaObject;
import dev.sqlapp.data.schemas.AbstractSchemaObjectCollection;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaObjectProperties;
import dev.sqlapp.util.AbstractSqlBuilder;
import dev.sqlapp.util.CommonUtils;

/**
 * Catalog生成クラス
 * 
 * @author satoh
 * 
 */
public abstract class AbstractCreateCatalogFactory<S extends AbstractSqlBuilder<?>>
		extends SimpleSqlFactory<Catalog, S> {

	private final Set<String> createCollectionOrder = CommonUtils.linkedSet();

	public AbstractCreateCatalogFactory() {
		initialize();
	}

	protected void initialize() {
		addCollectionOrder(SchemaObjectProperties.TABLE_SPACES.getLabel());
		addCollectionOrder(SchemaObjectProperties.ROLES.getLabel());
		addCollectionOrder(SchemaObjectProperties.USERS.getLabel());
		addCollectionOrder(SchemaObjectProperties.DIRECTORIES.getLabel());
		addCollectionOrder(SchemaObjectProperties.PARTITION_FUNCTIONS.getLabel());
		addCollectionOrder(SchemaObjectProperties.PARTITION_SCHEMES.getLabel());
		addCollectionOrder(SchemaObjectProperties.ASSEMBLIES.getLabel());
		addCollectionOrder(SchemaObjectProperties.SCHEMAS.getLabel());
		addCollectionOrder(SchemaObjectProperties.SCHEMA_PRIVILEGES.getLabel());
		addCollectionOrder(SchemaObjectProperties.PUBLIC_DB_LINKS.getLabel());
		addCollectionOrder(SchemaObjectProperties.PUBLIC_SYNONYMS.getLabel());
		addCollectionOrder(SchemaObjectProperties.USER_PRIVILEGES.getLabel());
		addCollectionOrder(SchemaObjectProperties.OBJECT_PRIVILEGES.getLabel());
		addCollectionOrder(SchemaObjectProperties.ROLE_PRIVILEGES.getLabel());
		addCollectionOrder(SchemaObjectProperties.ROLE_MEMBERS.getLabel());
		addCollectionOrder(SchemaObjectProperties.COLUMN_PRIVILEGES.getLabel());
	}

	protected void addCollectionOrder(String name) {
		createCollectionOrder.add(name);
	}

	protected Set<String> getCreateCollectionOrder() {
		return createCollectionOrder;
	}

	@Override
	public List<SqlOperation> createSql(final Catalog catalog) {
		List<SqlOperation> sqlList = list();
		Map<String, Object> map = catalog.toMap();
		for (String name : getCreateCollectionOrder()) {
			AbstractDbObjectCollection<?> sc = (AbstractDbObjectCollection<?>) map.get(name);
			if (sc != null) {
				addCreateDbObjectCollection(name, sc, sqlList);
			}
		}
		return sqlList;
	}

	/**
	 * Whether the server provides this object of the catalog, such as a schema for
	 * metadata or a privilege on it. Such an object is read but cannot be created.
	 */
	protected boolean isSystemObject(final AbstractDbObject<?> object) {
		return false;
	}

	protected void addCreateDbObjectCollection(String propertyName, AbstractDbObjectCollection<?> sc,
			List<SqlOperation> sqlList) {
		final Catalog catalog = SchemaObjectProperties.SCHEMAS.getLabel().equals(propertyName)
				? sc.getAncestor(Catalog.class)
				: null;
		if (catalog != null && NamedTypeDependencyOrder.hasCrossSchemaNamedTypeReferences(catalog)) {
			addCreateCrossSchemaCatalogSchemas(catalog, sqlList);
			return;
		}
		List<SqlOperation> projections = list();
		for (AbstractDbObject<?> schemaObject : sc) {
			if (isSystemObject(schemaObject))
				continue;
			@SuppressWarnings("rawtypes")
			SqlFactory sqlFactory = this.getSqlFactoryRegistry().getSqlFactory(schemaObject, SqlType.CREATE);
			@SuppressWarnings("unchecked")
			List<SqlOperation> operations = sqlFactory.createSql(schemaObject);
			for (SqlOperation operation : operations) {
				if (SchemaObjectProperties.SCHEMAS.getLabel().equals(propertyName)
						&& operation.getOriginal() instanceof dev.sqlapp.data.schemas.Projection) {
					projections.add(operation);
				} else {
					sqlList.add(operation);
				}
			}
		}
		// Projection sources can belong to a later schema in the same catalog.
		sqlList.addAll(projections);
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private void addCreateCrossSchemaCatalogSchemas(final Catalog catalog, final List<SqlOperation> sqlList) {
		final List<Schema> schemas = catalog.getSchemas().stream().filter(schema -> !isSystemObject(schema)).toList();
		if (schemas.isEmpty()) {
			return;
		}
		final SqlFactory<?> rawSchemaFactory = this.getSqlFactoryRegistry().getSqlFactory(schemas.getFirst(),
				SqlType.CREATE);
		if (!(rawSchemaFactory instanceof AbstractCreateSchemaFactory<?> schemaFactory)) {
			// Fallback to per-schema creation if dialect uses a non-standard schema factory
			for (final Schema schema : schemas) {
				final SqlFactory sqlFactory = this.getSqlFactoryRegistry().getSqlFactory(schema, SqlType.CREATE);
				sqlList.addAll(sqlFactory.createSql(schema));
			}
			return;
		}
		// 1. Emit all schema shells before any interdependent schema objects.
		for (final Schema schema : schemas) {
			schemaFactory.addCreateSchema(schema, sqlList);
		}
		// 2. Emit object collections across schemas in phase order, sorting all
		// Types and Domains together across schema boundaries.
		final String typesLabel = SchemaObjectProperties.TYPES.getLabel();
		final String domainsLabel = SchemaObjectProperties.DOMAINS.getLabel();
		final String projectionsLabel = SchemaObjectProperties.PROJECTIONS.getLabel();
		final List<SqlOperation> projections = list();
		boolean typesAndDomainsEmitted = false;
		for (final String name : schemaFactory.getCreateCollectionOrder()) {
			if (typesLabel.equals(name) || domainsLabel.equals(name)) {
				if (!typesAndDomainsEmitted) {
					final List<AbstractSchemaObject<?>> combined = list();
					for (final String phase : schemaFactory.getCreateCollectionOrder()) {
						if (!typesLabel.equals(phase) && !domainsLabel.equals(phase)) {
							continue;
						}
						for (final Schema schema : schemas) {
							final AbstractSchemaObjectCollection<?> col = (AbstractSchemaObjectCollection<?>) schema
									.toMap().get(phase);
							if (col == null || col.isEmpty()) {
								continue;
							}
							final AbstractSchemaObject<?> first = CommonUtils.first(col);
							final SqlFactory<?> factory = this.getSqlFactoryRegistry().getSqlFactory(first,
									SqlType.CREATE);
							List<AbstractSchemaObject<?>> sorted = CommonUtils
									.list((List<AbstractSchemaObject<?>>) col);
							if (factory instanceof AbstractSqlFactory) {
								sorted = ((AbstractSqlFactory) factory).sort(sorted);
							}
							combined.addAll(sorted);
						}
					}
					final List<AbstractSchemaObject<?>> ordered = schemaFactory.sortTypesAndDomains(null, combined);
					for (final AbstractSchemaObject<?> obj : ordered) {
						final SqlFactory factory = this.getSqlFactoryRegistry().getSqlFactory(obj, SqlType.CREATE);
						sqlList.addAll(factory.createSql(obj));
					}
					typesAndDomainsEmitted = true;
				}
				continue;
			}
			for (final Schema schema : schemas) {
				final AbstractSchemaObjectCollection<?> col = (AbstractSchemaObjectCollection<?>) schema.toMap()
						.get(name);
				if (col == null || col.isEmpty()) {
					continue;
				}
				final List<SqlOperation> targetList = projectionsLabel.equals(name) ? projections : sqlList;
				schemaFactory.addCreateSchemaObjectCollection(name, col, targetList);
			}
		}
		sqlList.addAll(projections);
	}

}
