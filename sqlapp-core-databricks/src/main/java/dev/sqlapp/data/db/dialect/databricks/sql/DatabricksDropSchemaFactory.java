/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import dev.sqlapp.data.db.sql.*;
import dev.sqlapp.data.schemas.Schema;

/** Drops an empty namespace; never implicitly cascades to its objects. */
public class DatabricksDropSchemaFactory extends AbstractSqlFactory<Schema, DatabricksSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Schema schema) {
		if (schema.getName() == null || schema.getName().isBlank())
			throw new IllegalArgumentException("DROP SCHEMA requires a name");
		var builder = createSqlBuilder(getDialect());
		builder._add("DROP SCHEMA ");
		if (getOptions().isDropIfExists())
			builder._add("IF EXISTS ");
		builder._add(getDialect().getObjectFullName(schema.getCatalogName(), schema.getName()))._add(" RESTRICT");
		return List.of(new SqlOperation(builder.toString(), SqlType.DROP, schema));
	}
}
