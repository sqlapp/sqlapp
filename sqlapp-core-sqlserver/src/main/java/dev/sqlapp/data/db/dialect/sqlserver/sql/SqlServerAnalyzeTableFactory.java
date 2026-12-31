package dev.sqlapp.data.db.dialect.sqlserver.sql;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAnalyzeTableFactory;
import dev.sqlapp.data.schemas.Table;

/** Updates existing table statistics using the server's default sampling. */
public class SqlServerAnalyzeTableFactory extends AbstractAnalyzeTableFactory<SqlServerSqlBuilder> {

	@Override
	protected void addAnalyzeTable(Table table, SqlServerSqlBuilder builder) {
		if (table == null || table.getName() == null || table.getName().isBlank()) {
			throw new IllegalArgumentException("UPDATE STATISTICS requires a table name.");
		}
		builder._add("UPDATE STATISTICS").space();
		builder.name(table, getOptions().isDecorateSchemaName());
	}
}
