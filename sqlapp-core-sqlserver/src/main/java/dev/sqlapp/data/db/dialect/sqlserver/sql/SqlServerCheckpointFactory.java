package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;

/** Explicit checkpoint of the connected database, with no per-object target. */
public class SqlServerCheckpointFactory extends AbstractSqlFactory<Object, SqlServerSqlBuilder> {
	@Override
	public List<SqlOperation> createSql() {
		return List.of(new SqlOperation("CHECKPOINT", SqlType.CHECKPOINT));
	}

	@Override
	public List<SqlOperation> createSql(Object target) {
		throw new IllegalArgumentException(
				"CHECKPOINT targets the connected database; use createSqlRequired(CHECKPOINT).");
	}
}
