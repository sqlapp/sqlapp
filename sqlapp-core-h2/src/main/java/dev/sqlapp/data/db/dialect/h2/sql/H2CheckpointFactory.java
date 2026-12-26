package dev.sqlapp.data.db.dialect.h2.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;

/** Explicit checkpoint of the connected database, with no per-object target. */
public class H2CheckpointFactory extends AbstractSqlFactory<Object, H2SqlBuilder> {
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
