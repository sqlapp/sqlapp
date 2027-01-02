/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.hsql.HsqlDdlDependencies;
import dev.sqlapp.data.db.sql.CreateSchemaFactory;
import dev.sqlapp.util.AbstractSqlBuilder;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.Schema;
import java.util.ArrayList;
import java.util.Map;
import java.util.stream.Collectors;
import dev.sqlapp.data.schemas.AbstractSchemaObjectCollection;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.dialect.hsql.HsqlTextTableSources;
import dev.sqlapp.data.db.dialect.hsql.HsqlTextTableSources.Source;

public class HsqlCreateSchemaFactory extends CreateSchemaFactory {
	@Override
	public List<SqlOperation> createSql(Schema schema) {
		return createSql(schema, Map.of());
	}

	public List<SqlOperation> createSql(Schema schema, Map<String, Source> bindings) {
		return HsqlDdlDependencies.order(collectSql(schema, bindings), List.of(schema), getSqlFactoryRegistry());
	}

	/** PUBLIC exists in every database. */
	@Override
	protected void addCreateSchema(final Schema schema, final List<SqlOperation> sqlList) {
		if (!"PUBLIC".equals(schema.getName())) {
			super.addCreateSchema(schema, sqlList);
		}
	}

	/** A schema without a recorded owner belongs to the user who runs the DDL. */
	@Override
	protected void addCreateObject(final Schema schema, final AbstractSqlBuilder<?> builder) {
		super.addCreateObject(schema, builder);
		final String owner = schema.getSpecifics().get("SCHEMA_OWNER");
		if (owner != null) {
			builder._add(" AUTHORIZATION ");
			builder._add(HsqlCreateRoleFactory.identifier(owner));
		}
	}

	List<SqlOperation> collectSql(Schema schema, Map<String, Source> bindings) {
		HsqlTextTableSources.validateBindings(bindings, schema.getTables().stream().filter(HsqlTextTableSources::isText)
				.map(HsqlTextTableSources::id).collect(Collectors.toSet()));
		var operations = new ArrayList<SqlOperation>();
		addCreateSchema(schema, operations);
		var values = schema.toMap();
		for (String property : getCreateCollectionOrder()) {
			if ("tables".equals(property)) {
				for (var table : schema.getTables()) {
					// Defer references so both sides of a foreign-key cycle exist first.
					var definition = table.clone();
					for (var fk : new ArrayList<>(definition.getConstraints().getForeignKeyConstraints())) {
						definition.getConstraints().remove(fk);
					}
					dev.sqlapp.data.db.sql.SqlFactory<dev.sqlapp.data.schemas.Table> factory = getSqlFactoryRegistry()
							.getSqlFactory(table, SqlType.CREATE);
					String id = HsqlTextTableSources.id(table);
					if (factory instanceof HsqlCreateTableFactory hsql) {
						operations.addAll(hsql.createSql(definition,
								bindings.containsKey(id) ? Map.of(id, bindings.get(id)) : Map.of()));
					} else {
						if (bindings.containsKey(id))
							throw new IllegalArgumentException(
									"Custom table factory must support explicit HSQLDB text sources");
						operations.addAll(factory.createSql(definition));
					}
					for (var fk : table.getConstraints().getForeignKeyConstraints()) {
						operations.addAll(getSqlFactoryRegistry().createSql(fk, SqlType.CREATE));
					}
				}
			} else if (values.get(property) instanceof AbstractSchemaObjectCollection<?> collection) {
				addCreateSchemaObjectCollection(property, collection, operations);
			}
		}
		return operations;
	}
}
