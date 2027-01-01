package dev.sqlapp.data.db.dialect.sqlserver.sql;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropDomainFactory;
import dev.sqlapp.data.schemas.Domain;

public class SqlServer2005DropDomainFactory extends AbstractDropDomainFactory<SqlServerSqlBuilder> {
	@Override
	protected void addDropObject(Domain domain, SqlServerSqlBuilder builder) {
		SqlServer2005CreateDomainFactory.validateIdentity(domain);
		builder._add("DROP TYPE ").name(domain, getOptions().isDecorateSchemaName());
	}
}
