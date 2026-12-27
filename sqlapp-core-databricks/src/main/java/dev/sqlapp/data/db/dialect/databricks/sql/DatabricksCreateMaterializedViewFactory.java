package dev.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import dev.sqlapp.data.db.sql.*;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.util.AbstractSqlBuilder;

public class DatabricksCreateMaterializedViewFactory extends SimpleSqlFactory<MaterializedView, AbstractSqlBuilder<?>> {
	@Override
	public List<SqlOperation> createSql(MaterializedView v) {
		if (v.getDefinition() == null || v.getDefinition().isEmpty())
			throw new IllegalArgumentException("Databricks materialized view requires a complete definition");
		return List.of(createOperation(String.join(System.lineSeparator(), v.getDefinition()), SqlType.CREATE, v));
	}
}
