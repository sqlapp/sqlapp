/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.PublicDbLink;

/** Azure SQL Database does not expose the instance-level linked-server lifecycle. */
public class AzureSqlDatabaseUnsupportedLinkedServerFactory extends SimpleSqlFactory<PublicDbLink, SqlServerSqlBuilder> {
	@Override public List<SqlOperation> createSql(PublicDbLink link) {
		throw new UnsupportedOperationException("Linked server lifecycle is unsupported on Azure SQL Database");
	}
}
