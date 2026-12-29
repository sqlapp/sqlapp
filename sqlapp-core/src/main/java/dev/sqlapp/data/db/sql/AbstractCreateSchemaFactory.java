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

import dev.sqlapp.data.schemas.AbstractSchemaObject;
import dev.sqlapp.data.schemas.AbstractSchemaObjectCollection;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaObjectProperties;
import dev.sqlapp.util.AbstractSqlBuilder;
import dev.sqlapp.util.CommonUtils;

/**
 * スキーマ生成クラス
 * 
 * @author satoh
 * 
 */
public abstract class AbstractCreateSchemaFactory<S extends AbstractSqlBuilder<?>> extends SimpleSqlFactory<Schema, S> {

	private final Set<String> createCollectionOrder = CommonUtils.linkedSet();

	public AbstractCreateSchemaFactory() {
		initialize();
	}

	protected void initialize() {
		addCollectionOrder(SchemaObjectProperties.CONSTANTS.getLabel());
		addCollectionOrder(SchemaObjectProperties.SEQUENCES.getLabel());
		addCollectionOrder(SchemaObjectProperties.OPERATORS.getLabel());
		addCollectionOrder(SchemaObjectProperties.OPERATOR_CLASSES.getLabel());
		addCollectionOrder(SchemaObjectProperties.PACKAGES.getLabel());
		addCollectionOrder(SchemaObjectProperties.TYPES.getLabel());
		addCollectionOrder(SchemaObjectProperties.DOMAINS.getLabel());
		addCollectionOrder(SchemaObjectProperties.FUNCTIONS.getLabel());
		addCollectionOrder(SchemaObjectProperties.PROCEDURES.getLabel());
		addCollectionOrder(SchemaObjectProperties.EXTERNAL_TABLES.getLabel());
		addCollectionOrder(SchemaObjectProperties.DB_LINKS.getLabel());
		addCollectionOrder(SchemaObjectProperties.TABLES.getLabel());
		addCollectionOrder(SchemaObjectProperties.PROJECTIONS.getLabel());
		addCollectionOrder(SchemaObjectProperties.TABLE_LINKS.getLabel());
		addCollectionOrder(SchemaObjectProperties.VIEWS.getLabel());
		addCollectionOrder(SchemaObjectProperties.MATERIALIZED_VIEW_LOGS.getLabel());
		addCollectionOrder(SchemaObjectProperties.MATERIALIZED_VIEWS.getLabel());
		addCollectionOrder(SchemaObjectProperties.RULES.getLabel());
		addCollectionOrder(SchemaObjectProperties.PACKAGE_BODIES.getLabel());
		addCollectionOrder(SchemaObjectProperties.TYPE_BODIES.getLabel());
		addCollectionOrder(SchemaObjectProperties.TRIGGERS.getLabel());
		addCollectionOrder(SchemaObjectProperties.SYNONYMS.getLabel());
		addCollectionOrder(SchemaObjectProperties.DIMENSIONS.getLabel());
		addCollectionOrder(SchemaObjectProperties.XML_SCHEMAS.getLabel());
		addCollectionOrder(SchemaObjectProperties.EVENTS.getLabel());
	}

	protected void addCollectionOrder(final String name) {
		createCollectionOrder.add(name);
	}

	protected Set<String> getCreateCollectionOrder() {
		return createCollectionOrder;
	}

	@Override
	public List<SqlOperation> createSql(final Schema schema) {
		return createSql(schema, null);
	}

	@Override
	public List<SqlOperation> createSql(final Schema schema, final DdlGenerationScope outerScope) {
		final DdlGenerationScope scope = outerScope != null ? outerScope : DdlGenerationScope.of(getOptions(), schema);
		final List<SqlOperation> sqlList = list();
		addCreateSchema(schema, sqlList);
		final Map<String, Object> map = schema.toMap();
		final String typesLabel = SchemaObjectProperties.TYPES.getLabel();
		final String domainsLabel = SchemaObjectProperties.DOMAINS.getLabel();
		final boolean mergeTypesAndDomains = getCreateCollectionOrder().contains(typesLabel)
				&& getCreateCollectionOrder().contains(domainsLabel)
				&& NamedTypeDependencyOrder.hasNamedTypeReferences(schema);
		boolean typesAndDomainsEmitted = false;
		for (final String name : getCreateCollectionOrder()) {
			if (mergeTypesAndDomains && (typesLabel.equals(name) || domainsLabel.equals(name))) {
				if (!typesAndDomainsEmitted) {
					addCreateTypesAndDomains(schema, map, typesLabel, domainsLabel, sqlList);
					typesAndDomainsEmitted = true;
				}
				continue;
			}
			final AbstractSchemaObjectCollection<?> sc = (AbstractSchemaObjectCollection<?>) map.get(name);
			if (sc != null) {
				addCreateSchemaObjectCollection(name, sc, sqlList);
			}
		}
		NamedTypeDdlValidator.validateAndCollectWarnings(schema, scope);
		if (outerScope != null && outerScope.isBatchManaged()) {
			return sqlList;
		}
		return NamedTypeDdlValidator.appendTrailingWarnings(sqlList, scope.toWarningOperations());
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	protected void addCreateTypesAndDomains(final Schema schema, final Map<String, Object> map, final String typesLabel,
			final String domainsLabel, final List<SqlOperation> sqlList) {
		final List<AbstractSchemaObject<?>> combined = list();
		for (final String name : getCreateCollectionOrder()) {
			if (!typesLabel.equals(name) && !domainsLabel.equals(name)) {
				continue;
			}
			final AbstractSchemaObjectCollection<?> sc = (AbstractSchemaObjectCollection<?>) map.get(name);
			if (sc == null || sc.isEmpty()) {
				continue;
			}
			final AbstractSchemaObject<?> first = CommonUtils.first(sc);
			final SqlFactory<?> sqlFactory = this.getSqlFactoryRegistry().getSqlFactory(first, SqlType.CREATE);
			List<AbstractSchemaObject<?>> sorted = CommonUtils.list((List<AbstractSchemaObject<?>>) sc);
			if (sqlFactory instanceof AbstractSqlFactory) {
				sorted = ((AbstractSqlFactory) sqlFactory).sort(sorted);
			}
			combined.addAll(sorted);
		}
		if (combined.isEmpty()) {
			return;
		}
		final List<AbstractSchemaObject<?>> ordered = sortTypesAndDomains(schema, combined);
		addCreateSortedSchemaObjectCollection(typesLabel, ordered, sqlList);
	}

	protected List<AbstractSchemaObject<?>> sortTypesAndDomains(final Schema schema,
			final List<AbstractSchemaObject<?>> combined) {
		return NamedTypeDependencyOrder.sortForCreate(combined);
	}

	protected void addCreateSchema(final Schema schema, final List<SqlOperation> sqlList) {
		if (CommonUtils.isEmpty(schema.getName())) {
			// An unnamed Schema is the session's current schema, which exists.
			return;
		}
		final S builder = createSqlBuilder();
		addCreateObject(schema, builder);
		addSql(sqlList, builder, SqlType.CREATE, schema);
	}

	protected void addCreateObject(final Schema obj, final S builder) {
		builder.create().schema();
		builder.name(obj);
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	protected void addCreateSchemaObjectCollection(final String propertyName,
			final AbstractSchemaObjectCollection<?> sc, final List<SqlOperation> sqlList) {
		final AbstractSchemaObject<?> s = CommonUtils.first(sc);
		if (s == null) {
			return;
		}
		final SqlFactory<?> sqlFactory = this.getSqlFactoryRegistry().getSqlFactory(s, SqlType.CREATE);
		if (sqlFactory instanceof AbstractSqlFactory) {
			List<AbstractSchemaObject<?>> sorted = CommonUtils.list((List<AbstractSchemaObject<?>>) sc);
			sorted = ((AbstractSqlFactory) sqlFactory).sort(sorted);
			addCreateSortedSchemaObjectCollection(propertyName, sorted, sqlList);
		} else {
			addCreateSchemaObjectCollection(propertyName, sc, sqlList);
		}
	}

	protected void addCreateSortedSchemaObjectCollection(final String propertyName,
			final List<? extends AbstractSchemaObject<?>> sc, final List<SqlOperation> sqlList) {
		for (final AbstractSchemaObject<?> schemaObject : sc) {
			@SuppressWarnings("rawtypes")
			final SqlFactory sqlFactory = this.getSqlFactoryRegistry().getSqlFactory(schemaObject, SqlType.CREATE);
			@SuppressWarnings("unchecked")
			final List<SqlOperation> operations = sqlFactory.createSql(schemaObject);
			sqlList.addAll(operations);
		}
	}

}
