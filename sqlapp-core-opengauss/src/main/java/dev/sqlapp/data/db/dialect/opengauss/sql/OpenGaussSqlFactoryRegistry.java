/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres92SqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres93AlterMviewFactory;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres93DropMviewFactory;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres93RefreshMviewFactory;
import dev.sqlapp.data.db.sql.DropNamedObjectFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Mview;
import dev.sqlapp.data.schemas.Synonym;
import dev.sqlapp.data.schemas.Table;

/**
 * openGauss SQL factories: the PostgreSQL 9.2 factories with openGauss tables
 * and the materialized views that openGauss provides.
 */
public class OpenGaussSqlFactoryRegistry extends Postgres92SqlFactoryRegistry {
	public OpenGaussSqlFactoryRegistry(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Table.class, SqlType.CREATE, OpenGaussCreateTableFactory.class);
		registerSqlFactory(Mview.class, SqlType.CREATE, OpenGaussCreateMviewFactory.class);
		registerSqlFactory(Mview.class, SqlType.ALTER, Postgres93AlterMviewFactory.class);
		registerSqlFactory(Mview.class, SqlType.DROP, Postgres93DropMviewFactory.class);
		registerSqlFactory(Mview.class, SqlType.REFRESH, Postgres93RefreshMviewFactory.class);
		registerSqlFactory(Index.class, SqlType.CREATE, OpenGaussCreateIndexFactory.class);
		registerSqlFactory(Index.class, SqlType.DROP, DropNamedObjectFactory.class);
		registerSqlFactory(Synonym.class, SqlType.CREATE, OpenGaussCreateSynonymFactory.class);
		registerSqlFactory(Synonym.class, SqlType.ALTER, OpenGaussCreateSynonymFactory.class);
		registerSqlFactory(Synonym.class, SqlType.DROP, DropNamedObjectFactory.class);
	}
}
