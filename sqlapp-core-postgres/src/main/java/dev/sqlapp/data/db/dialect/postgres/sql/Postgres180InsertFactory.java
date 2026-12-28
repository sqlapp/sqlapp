package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.sql.InsertFactory;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;

public class Postgres180InsertFactory extends InsertFactory {
	@Override
	protected void addInsertAfter(Table table, AbstractSqlBuilder<?> builder) {
		Postgres180ReturningSupport.add(table, createSqlSignature(table), getTableOptions(), builder);
	}
}
