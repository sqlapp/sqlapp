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
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.Schema;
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
		registerSqlFactory(Table.class, SqlType.MERGE, BigQueryMergeFactory.class);
		registerSqlFactory(View.class, SqlType.CREATE, BigQueryCreateViewFactory.class);
		registerSqlFactory(View.class, SqlType.ALTER, BigQueryAlterViewFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.CREATE, BigQueryCreateMaterializedViewFactory.class);
		registerSqlFactory(Function.class, SqlType.CREATE, BigQueryCreateFunctionFactory.class);
		registerSqlFactory(Procedure.class, SqlType.CREATE, BigQueryCreateProcedureFactory.class);
	}
}
