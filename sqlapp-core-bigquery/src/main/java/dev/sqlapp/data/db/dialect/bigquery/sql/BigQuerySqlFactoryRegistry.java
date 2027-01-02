/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaPrivilege;
import dev.sqlapp.data.schemas.State;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;

/**
 * SQL factory registry for Google BigQuery (GoogleSQL).
 */
public class BigQuerySqlFactoryRegistry extends SimpleSqlFactoryRegistry {

	public BigQuerySqlFactoryRegistry(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Schema.class, SqlType.CREATE, BigQueryCreateSchemaFactory.class);
		registerSqlFactory(Schema.class, SqlType.ALTER, BigQueryAlterSchemaFactory.class);
		registerSqlFactory(Schema.class, SqlType.DROP, BigQueryDropSchemaFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE, BigQueryCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, BigQueryCreateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, BigQueryAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.DROP, BigQueryDropTableFactory.class);
		registerSqlFactory(Table.class, SqlType.DELETE_ALL, BigQueryAllRowsFactories.Delete.class);
		registerSqlFactory(Table.class, SqlType.UPDATE_TABLE, BigQueryAllRowsFactories.Update.class);
		registerSqlFactory(Table.class, SqlType.MERGE, BigQueryMergeFactory.class);
		registerSqlFactory(View.class, SqlType.CREATE, BigQueryCreateViewFactory.class);
		registerSqlFactory(View.class, SqlType.ALTER, BigQueryAlterViewFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.CREATE, BigQueryCreateMaterializedViewFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.DROP, BigQueryDropMaterializedViewFactory.class);
		registerSqlFactory(Function.class, SqlType.DROP, BigQueryDropFunctionFactory.class);
		registerSqlFactory(Function.class, SqlType.CREATE, BigQueryCreateFunctionFactory.class);
		registerSqlFactory(Procedure.class, SqlType.CREATE, BigQueryCreateProcedureFactory.class);
		registerSqlFactory(ObjectPrivilege.class, SqlType.GRANT, BigQueryGrantObjectPrivilegeFactory.class);
		registerSqlFactory(ObjectPrivilege.class, SqlType.REVOKE, BigQueryRevokeObjectPrivilegeFactory.class);
		registerSqlFactory(ObjectPrivilege.class, State.Added, SqlType.GRANT);
		registerSqlFactory(ObjectPrivilege.class, State.Deleted, SqlType.REVOKE);
		registerSqlFactory(SchemaPrivilege.class, SqlType.GRANT, BigQueryGrantSchemaPrivilegeFactory.class);
		registerSqlFactory(SchemaPrivilege.class, SqlType.REVOKE, BigQueryRevokeSchemaPrivilegeFactory.class);
		registerSqlFactory(SchemaPrivilege.class, State.Added, SqlType.GRANT);
		registerSqlFactory(SchemaPrivilege.class, State.Deleted, SqlType.REVOKE);
	}
}
