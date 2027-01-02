/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;
import java.util.Map;
import dev.sqlapp.data.db.sql.CreateSchemaFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.AbstractSchemaObjectCollection;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.AbstractSchemaObject;
import dev.sqlapp.data.db.dialect.postgres.PostgresSchemaObject.Kind;
import dev.sqlapp.data.db.dialect.postgres.PostgresSchemaObjects;

/**
 * Adds PostgreSQL-only definitions at their schema creation dependency
 * boundaries.
 */
public class PostgresCreateSchemaFactory extends CreateSchemaFactory {
	/** An operator needs its function and types, which the shared order creates later. */
	@Override
	protected void initialize() {
		super.initialize();
		var order = new java.util.ArrayList<>(getCreateCollectionOrder());
		var operators = List.of("operators", "operatorClasses");
		order.removeAll(operators);
		order.addAll(order.indexOf("procedures") + 1, operators);
		getCreateCollectionOrder().clear();
		getCreateCollectionOrder().addAll(order);
	}

	@Override
	protected void addCreateSortedSchemaObjectCollection(String property,
			List<? extends AbstractSchemaObject<?>> objects, List<SqlOperation> sql) {
		super.addCreateSortedSchemaObjectCollection(property,
				objects.stream().filter(o -> !o.getSpecifics().containsKey("postgres.extension")).toList(), sql);
	}

	@Override
	protected void addCreateSchema(Schema schema, List<SqlOperation> sql) {
		super.addCreateSchema(schema, sql);
		append(schema, Kind.COLLATION, sql);
	}

	@Override
	protected void addCreateSchemaObjectCollection(String property, AbstractSchemaObjectCollection<?> collection,
			List<SqlOperation> sql) {
		if (property.equals("views")) {
			append(collection.getSchema(), Kind.FOREIGN_TABLE, sql);
		}
		if (property.equals("operatorClasses")) {
			append(collection.getSchema(), Kind.OPERATOR_FAMILY, sql);
		}
		super.addCreateSchemaObjectCollection(property, collection, sql);
	}

	@Override
	public List<SqlOperation> createSql(Schema schema) {
		var sql = super.createSql(schema);
		append(schema, Kind.POLICY, sql);
		append(schema, Kind.ROW_SECURITY, sql);
		append(schema, Kind.STATISTICS, sql);
		return sql;
	}

	private void append(Schema schema, Kind kind, List<SqlOperation> sql) {
		var selected = PostgresSchemaObjects.get(schema).stream().filter(o -> o.kind() == kind).toList();
		for (var object : selected) {
			for (String definition : PostgresSchemaObjects.createSql(object, Map.of())) {
				sql.add(new SqlOperation(definition, SqlType.CREATE, schema));
			}
		}
	}
}
