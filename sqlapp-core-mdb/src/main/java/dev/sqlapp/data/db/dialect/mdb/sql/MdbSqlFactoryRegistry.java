/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mdb.
 */
package dev.sqlapp.data.db.dialect.mdb.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;

/** SQL factory registry for Microsoft Access SQL. */
public class MdbSqlFactoryRegistry extends SimpleSqlFactoryRegistry {

	public MdbSqlFactoryRegistry(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Table.class, SqlType.CREATE, MdbCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, MdbAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE, MdbTruncateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.INSERT_SELECT_NOT_EXISTS, MdbInsertSelectNotExistsFactory.class);
		registerSqlFactory(Table.class, SqlType.INSERT, MdbInsertFactory.class);
		registerSqlFactory(Table.class, SqlType.SELECT, MdbSelectFactory.class);
		registerSqlFactory(Table.class, SqlType.UPDATE, MdbUpdateFactory.class);
		registerSqlFactory(Table.class, SqlType.DELETE, MdbDeleteFactory.class);
		registerSqlFactory(Table.class, SqlType.MERGE, MdbUnsupportedMergeFactory.class);
		registerSqlFactory(Index.class, SqlType.CREATE, MdbCreateIndexFactory.class);
		registerSqlFactory(Index.class, SqlType.DROP, MdbDropIndexFactory.class);
		registerSqlFactory(ForeignKeyConstraint.class, SqlType.CREATE, MdbCreateForeignKeyConstraintFactory.class);
		registerSqlFactory(View.class, SqlType.CREATE, MdbUnsupportedViewFactory.class);
		registerSqlFactory(View.class, SqlType.DROP, MdbUnsupportedViewFactory.class);
	}
}
