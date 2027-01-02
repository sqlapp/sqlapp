package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

public class Postgres150CreateIndexFactory extends Postgres110CreateIndexFactory {
	@Override
	protected void addIncludesAfter(Index obj, Table table, PostgresSqlBuilder builder) {
		if (obj.isUnique()) {
			PostgresConstraintOptions.appendNullsNotDistinct(obj.getName(), obj.getNullsDistinct(), builder);
		}
	}
}
