/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.TableSpace;

/** Filegroups are service-managed: keep the skip visible without emitting DDL. */
public class AzureSqlDatabaseTableSpaceFactory extends SimpleSqlFactory<TableSpace, SqlServerSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(TableSpace space) {
		return List.of(new SqlOperation("-- Skipped filegroup CREATE/DROP: Azure SQL Database manages filegroups.",
				SqlType.COMMENT, space));
	}
}
