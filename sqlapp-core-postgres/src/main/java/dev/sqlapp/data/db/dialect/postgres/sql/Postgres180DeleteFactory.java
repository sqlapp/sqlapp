package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.sql.DeleteFactory;
import dev.sqlapp.data.db.sql.SqlSignature;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;

public class Postgres180DeleteFactory extends DeleteFactory {
	@Override
	protected void addDeleteAfter(Table table, SqlSignature sqlSignature, AbstractSqlBuilder<?> builder) {
		Postgres180ReturningSupport.add(table, sqlSignature, getTableOptions(), builder);
	}
}
