package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.sql.SqlSignature;
import dev.sqlapp.data.db.sql.UpdateFactory;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;

public class Postgres180UpdateFactory extends UpdateFactory {
	@Override
	protected void addUpdateAfter(Table table, SqlSignature sqlSignature, AbstractSqlBuilder<?> builder) {
		Postgres180ReturningSupport.add(table, sqlSignature, getTableOptions(), builder);
	}
}
