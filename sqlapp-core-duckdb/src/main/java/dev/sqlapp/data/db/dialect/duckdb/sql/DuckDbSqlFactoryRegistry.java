/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-duckdb.
 */
package dev.sqlapp.data.db.dialect.duckdb.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.View;

/**
 * SQL factories for DuckDB.
 */
public class DuckDbSqlFactoryRegistry extends SimpleSqlFactoryRegistry {

	public DuckDbSqlFactoryRegistry(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllStateSqls() {
		super.initializeAllStateSqls();
		registerSqlFactory(Sequence.class, dev.sqlapp.data.schemas.State.Modified, SqlType.ALTER);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Table.class, SqlType.CREATE, DuckDbCreateTableFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ForeignKeyConstraint.class, SqlType.CREATE,
				DuckDbCreateForeignKeyConstraintFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, DuckDbAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.DROP, DuckDbDropTableFactory.class);
		registerSqlFactory(Table.class, SqlType.MERGE, DuckDbMergeFactory.class);
		registerSqlFactory(Table.class, SqlType.SELECT_FOR_APP, DuckDbSelectForAppFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, DuckDbCreateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE_TEMPORARY, DuckDbTruncateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ANALYZE, DuckDbAnalyzeTableFactory.class);
		registerSqlFactory(Catalog.class, SqlType.DEFRAG, DuckDbCheckpointFactory.class);
		registerSqlFactory(Catalog.class, SqlType.CHECKPOINT, DuckDbExplicitCheckpointFactory.class);
		registerSqlFactory(SqlType.CHECKPOINT, DuckDbExplicitCheckpointFactory.class);
		registerSqlFactory(Function.class, SqlType.CREATE, DuckDbCreateFunctionFactory.class);
		registerSqlFactory(Function.class, SqlType.DROP, DuckDbDropFunctionFactory.class);
		registerSqlFactory(Domain.class, SqlType.CREATE, DuckDbCreateDomainFactory.class);
		registerSqlFactory(Domain.class, SqlType.DROP, DuckDbDropDomainFactory.class);
		registerSqlFactory(Type.class, SqlType.CREATE, DuckDbCreateTypeFactory.class);
		registerSqlFactory(Type.class, SqlType.DROP, DuckDbDropTypeFactory.class);
		registerSqlFactory(Index.class, SqlType.CREATE, DuckDbCreateIndexFactory.class);
		registerSqlFactory(Sequence.class, SqlType.CREATE, DuckDbCreateSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.ALTER, DuckDbAlterSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.SEQUENCE_NEXT_VALUES, DuckDbSequenceNextValuesFactory.class);
		for (final Class<?> type : java.util.List.<Class<?>>of(Table.class, View.class, Column.class, Index.class,
				Sequence.class, Function.class, Domain.class, Type.class)) {
			registerSqlFactory(type, SqlType.SET_COMMENT, DuckDbSetCommentFactory.class);
		}
	}
}
