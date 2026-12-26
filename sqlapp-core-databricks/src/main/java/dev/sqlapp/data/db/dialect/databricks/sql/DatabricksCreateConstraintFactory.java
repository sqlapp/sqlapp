/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.databricks.util.DatabricksSqlBuilder;
import dev.sqlapp.data.db.sql.*;
import dev.sqlapp.data.schemas.*;

/**
 * Adds an explicitly requested constraint using the same validation as CREATE
 * TABLE.
 */
public class DatabricksCreateConstraintFactory extends AbstractSqlFactory<Constraint, DatabricksSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Constraint constraint) {
		if (constraint instanceof ForeignKeyConstraint fk && fk.isVirtual())
			return List.of();
		if (constraint.getTableName() == null || constraint.getTableName().isBlank())
			throw new IllegalArgumentException("Constraint requires an owning table");
		var builder = createSqlBuilder(getDialect());
		builder._add("ALTER TABLE ")._add(getDialect().getObjectFullName(constraint.getCatalogName(),
				constraint.getSchemaName(), constraint.getTableName()))._add(" ADD ");
		DatabricksConstraintSql.definition(constraint, builder);
		return List.of(new SqlOperation(builder.toString(), SqlType.CREATE, constraint));
	}
}
