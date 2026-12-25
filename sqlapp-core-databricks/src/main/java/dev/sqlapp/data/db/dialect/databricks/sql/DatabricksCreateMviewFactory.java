package dev.sqlapp.data.db.dialect.databricks.sql;

import java.util.List;
import dev.sqlapp.data.db.sql.*;
import dev.sqlapp.data.schemas.Mview;
import dev.sqlapp.util.AbstractSqlBuilder;

public class DatabricksCreateMviewFactory extends SimpleSqlFactory<Mview, AbstractSqlBuilder<?>> {
	@Override
	public List<SqlOperation> createSql(Mview v) {
		if (v.getDefinition() == null || v.getDefinition().isEmpty())
			throw new IllegalArgumentException("Databricks materialized view requires a complete definition");
		return List.of(createOperation(String.join(System.lineSeparator(), v.getDefinition()), SqlType.CREATE, v));
	}
}
